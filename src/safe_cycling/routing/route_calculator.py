"""
Route Calculator - Calculates optimal cycling routes.
"""

from __future__ import annotations

import math
import os
from typing import Any, Dict, List, Optional, Tuple

import geopandas as gpd
import networkx as nx
import osmnx as ox
import pandas as pd
from pyproj import Transformer
from shapely.geometry import LineString
from shapely.ops import linemerge

from safe_cycling.config import Config, load_config


class RouteCalculator:
    """Calculates optimal cycling routes using different weighting strategies."""

    # Keep a small distance component in the safety-prioritized route. This
    # mirrors the GraphHopper implementation and prevents zero-score edges
    # (notably rule-based independent lanes) from becoming cost-free.
    SAFEST_DISTANCE_TIE_BREAKER = 0.005

    def __init__(
        self,
        G: Optional[nx.MultiDiGraph] = None,
        config: Optional[Config] = None,
        config_file: str = "config/network.ini",
        weight_option: str = "adjusted_score"
    ):
        """
        Initialize the RouteCalculator.

        Parameters:
            G: The NetworkX graph representing the bike network.
            config: Pre-loaded Config object. If None, loads from config_file.
            config_file: Path to configuration file (used if config is None).
            weight_option: Weighting scheme ('adjusted_score', 'length',
                'adjusted_score_length'). ``adjusted_score`` is the
                length-weighted safety-prioritized cost
                ``length * (0.005 + adjusted_score)``.
        """
        self.config = config if config is not None else load_config(config_file)

        self.weight_column = self.config.routing.weight_column
        self.projection_code = self.config.osmnx.projection_code

        if self.config.routing.start_pos is None or self.config.routing.end_pos is None:
            raise ValueError("START_POS and END_POS must be specified in config.")

        self.start_lat, self.start_lon = self.config.routing.start_pos
        self.end_lat, self.end_lon = self.config.routing.end_pos

        self.weight_option = weight_option
        self.transformer = Transformer.from_crs("EPSG:4326", self.projection_code, always_xy=True)
        self.G = G
        self.safe_threshold = 0.4

    def prepare_graph(self) -> None:
        """Set the weight attribute for each edge based on the selected weight option."""
        for u, v, key, data in self.G.edges(keys=True, data=True):
            if data.get('push_lane', 0) == 1:
                data['weight'] = float('inf')
                continue

            adjusted_score = data.get(self.weight_column)
            length = data.get('length', 1)

            if adjusted_score is None:
                adjusted_score = float('inf')
            else:
                try:
                    adjusted_score = float(adjusted_score)
                except (TypeError, ValueError):
                    adjusted_score = float('inf')

            if math.isnan(adjusted_score):
                adjusted_score = float('inf')
            elif adjusted_score < 0:
                adjusted_score = 0.0

            if self.weight_option == 'adjusted_score':
                data['weight'] = length * (
                    self.SAFEST_DISTANCE_TIE_BREAKER + adjusted_score
                )
            elif self.weight_option == 'length':
                data['weight'] = length
            elif self.weight_option == 'adjusted_score_length':
                data['weight'] = length * (1.0 + adjusted_score)
            else:
                raise ValueError(f"Unknown weight option: {self.weight_option}")

    @staticmethod
    def _minimum_weight_edge(edge_data: Dict[int, Dict[str, Any]]) -> Dict[str, Any]:
        """Return the parallel edge selected by NetworkX's Dijkstra weight.

        ``nx.dijkstra_path`` returns only a node sequence for a MultiDiGraph.
        NetworkX evaluates parallel edges using their minimum weight, so route
        geometry and statistics must select the same edge instead of relying
        on dictionary insertion order.
        """

        def edge_weight(item: Tuple[int, Dict[str, Any]]) -> float:
            value = item[1].get('weight', float('inf'))
            try:
                parsed = float(value)
            except (TypeError, ValueError):
                return float('inf')
            return parsed if not math.isnan(parsed) else float('inf')

        return min(edge_data.items(), key=edge_weight)[1]

    def _route_edge_data(self, u: int, v: int) -> Optional[Dict[str, Any]]:
        """Return the exact parallel edge used for a routed node pair."""
        if self.G.has_edge(u, v):
            edge_data = self.G.get_edge_data(u, v)
        elif self.G.has_edge(v, u):
            edge_data = self.G.get_edge_data(v, u)
        else:
            return None
        return self._minimum_weight_edge(edge_data)

    def transform_point(self, lon: float, lat: float) -> Tuple[float, float]:
        """Transform a point from EPSG:4326 to the network's CRS."""
        x, y = self.transformer.transform(lon, lat)
        return x, y

    def find_nearest_node(self, x: float, y: float) -> int:
        """Find the nearest node in the network to the given point."""
        return ox.nearest_nodes(self.G, X=x, Y=y)

    @staticmethod
    def _is_routable_edge(data: Dict[str, Any]) -> bool:
        """True for an edge a cyclist may ride: not a push lane and with a finite weight."""
        if int(data.get('push_lane', 0) or 0) == 1:
            return False
        try:
            weight = float(data.get('weight', 1.0))
        except (TypeError, ValueError):
            return False
        return math.isfinite(weight)

    def find_nearest_routable_node(self, x: float, y: float, outgoing: bool) -> int:
        """Find the nearest node that has a rideable edge leaving it (start) or entering it (end).

        Push lanes stay in the graph but are never ridden. The nearest node to an
        address is often on a footway or steps, so snapping to it would leave the
        router without a finite path. Snapping to the nearest node with a rideable
        edge in the travel direction avoids that.
        """
        if outgoing:
            edges = self.G.out_edges(keys=True, data=True)
        else:
            edges = self.G.in_edges(keys=True, data=True)
        candidates = {
            u if outgoing else v for u, v, _, data in edges if self._is_routable_edge(data)
        }
        if not candidates:
            return self.find_nearest_node(x, y)
        return ox.nearest_nodes(self.G.subgraph(candidates), X=x, Y=y)

    @staticmethod
    def _finite_weight(u: int, v: int, edge_data: Dict[int, Dict[str, Any]]) -> Optional[float]:
        """Dijkstra weight that hides infinite-weight edges instead of routing through them.

        ``edge_data`` holds the parallel edges between ``u`` and ``v``. Returning
        ``None`` makes NetworkX skip the connection, so an unreachable target
        raises ``NetworkXNoPath`` rather than yielding an arbitrary infinite-cost path.
        """
        weights = []
        for data in edge_data.values():
            try:
                weights.append(float(data.get('weight', 1.0)))
            except (TypeError, ValueError):
                continue
        finite = [w for w in weights if math.isfinite(w)]
        return min(finite) if finite else None

    def _distance(self, node_a: int, node_b: int) -> float:
        """Approximate distance between two nodes in metres (projected or WGS84 graph)."""
        a, b = self.G.nodes[node_a], self.G.nodes[node_b]
        if ox.projection.is_projected(self.G.graph.get('crs', 'EPSG:4326')):
            return math.hypot(a['x'] - b['x'], a['y'] - b['y'])
        return float(ox.distance.great_circle(a['y'], a['x'], b['y'], b['x']))

    def calculate_route(self) -> Optional[List[int]]:
        """
        Calculate the shortest route between start and end positions.

        Returns:
            List of node IDs representing the route, or None if no path found.
        """
        start_x, start_y = self.transform_point(self.start_lon, self.start_lat)
        end_x, end_y = self.transform_point(self.end_lon, self.end_lat)

        start_node = self.find_nearest_routable_node(start_x, start_y, outgoing=True)
        end_node = self.find_nearest_routable_node(end_x, end_y, outgoing=False)
        snapped = (("Start", start_node, start_x, start_y), ("End", end_node, end_x, end_y))
        for label, node, x, y in snapped:
            nearest = self.find_nearest_node(x, y)
            if nearest != node:
                print(
                    f"{label} snapped to the nearest rideable node "
                    f"({self._distance(nearest, node):.0f} m from the nearest node, "
                    "which is only reachable via push lanes)."
                )

        try:
            return nx.dijkstra_path(
                self.G, source=start_node, target=end_node, weight=self._finite_weight
            )
        except nx.NetworkXNoPath:
            print("No path found between the specified points.")
            return None

    def get_route_geometry(self, route: Optional[List[int]]) -> Optional[LineString]:
        """
        Generate the geometry of the route by concatenating edge geometries.

        Parameters:
            route: List of node IDs representing the route.

        Returns:
            The geometry of the route.
        """
        if route is None or len(route) < 2:
            print("Cannot create route geometry: route is None or too short.")
            return None

        edge_geometries = []

        def append_line_parts(geometry: Any) -> None:
            """Flatten line and multi-line edge geometries for ``linemerge``."""
            if geometry.geom_type == "LineString":
                edge_geometries.append(geometry)
            elif hasattr(geometry, "geoms"):
                for part in geometry.geoms:
                    append_line_parts(part)

        for u, v in zip(route[:-1], route[1:]):
            data = self._route_edge_data(u, v)
            if data is None:
                continue

            if 'geometry' in data:
                edge_geom = data['geometry']
            else:
                x1, y1 = self.G.nodes[u]['x'], self.G.nodes[u]['y']
                x2, y2 = self.G.nodes[v]['x'], self.G.nodes[v]['y']
                edge_geom = LineString([(x1, y1), (x2, y2)])
            append_line_parts(edge_geom)

        if edge_geometries:
            return linemerge(edge_geometries)
        print("No geometries found for the route.")
        return None

    def save_route(self, route_line: Optional[LineString], filename: str = 'route.gpkg') -> None:
        """Save the route geometry to a GeoPackage."""
        if route_line is None:
            print("No route to save.")
            return

        route_gdf = gpd.GeoDataFrame(geometry=[route_line], crs=self.projection_code)
        route_gdf.to_file(filename, driver='GPKG')
        print(f"Route saved to {filename}.")

    def get_route_statistics(self, route: Optional[List[int]]) -> Optional[Dict[str, float]]:
        """
        Calculate route statistics.

        Returns:
            Dictionary with total_length_m, num_segments, sum_adjusted_score,
            exposure_length_weighted, mean_score_per_segment,
            length_weighted_mean_score, and safe_distance_share.
        """
        if route is None or len(route) < 2:
            return None

        total_length = 0.0
        num_segments = 0
        sum_adjusted_score = 0.0
        exposure_len_weighted = 0.0
        safe_length = 0.0

        for u, v in zip(route[:-1], route[1:]):
            data = self._route_edge_data(u, v)
            if data is None:
                continue

            length = float(data.get('length', 0) or 0)
            adjusted_score = float(data.get(self.weight_column, 0) or 0)

            total_length += length
            num_segments += 1
            sum_adjusted_score += adjusted_score
            exposure_len_weighted += adjusted_score * length
            if adjusted_score <= self.safe_threshold:
                safe_length += length

        if num_segments == 0 or total_length <= 0:
            return {
                'total_length_m': 0.0, 'num_segments': 0, 'sum_adjusted_score': 0.0,
                'exposure_length_weighted': 0.0, 'mean_score_per_segment': 0.0,
                'length_weighted_mean_score': 0.0, 'safe_distance_share': 0.0,
            }

        return {
            'total_length_m': total_length,
            'num_segments': num_segments,
            'sum_adjusted_score': sum_adjusted_score,
            'exposure_length_weighted': exposure_len_weighted,
            'mean_score_per_segment': sum_adjusted_score / num_segments,
            'length_weighted_mean_score': exposure_len_weighted / total_length,
            'safe_distance_share': safe_length / total_length,
        }

    def preprocess_data(self, final_gdf: gpd.GeoDataFrame) -> None:
        """Add 'adjusted_score' and 'length' to the NetworkX graph edges."""
        score_column = self.weight_column
        push_lane_column = 'push_lane'

        if score_column not in final_gdf.columns:
            raise ValueError(f"Column '{score_column}' not found in final_gdf.")

        final_gdf[score_column] = pd.to_numeric(final_gdf[score_column], errors='coerce').fillna(0)

        if push_lane_column in final_gdf.columns:
            final_gdf[push_lane_column] = pd.to_numeric(
                final_gdf[push_lane_column], errors='coerce'
            ).fillna(0).astype(int)
        else:
            final_gdf[push_lane_column] = 0

        for u, v, key, data in self.G.edges(keys=True, data=True):
            data[score_column] = 0
            data['length'] = data.get('length', 1)
            data[push_lane_column] = data.get(push_lane_column, 0)

        for _, row in final_gdf.iterrows():
            u, v = row['u'], row['v']
            key = row.get('key', 0)
            score = row[score_column]
            length = row.get('length', 1)
            push_lane_value = int(row.get(push_lane_column, 0))

            if self.G.has_edge(u, v, key=key):
                self.G[u][v][key][score_column] = score
                self.G[u][v][key]['length'] = length
                self.G[u][v][key][push_lane_column] = push_lane_value
            elif self.G.has_edge(v, u, key=key):
                self.G[v][u][key][score_column] = score
                self.G[v][u][key]['length'] = length
                self.G[v][u][key][push_lane_column] = push_lane_value

    def calculate_routes_for_all_weights(
        self,
        final_gdf: gpd.GeoDataFrame,
        weight_options: List[str],
        output_dir: str = "routes",
    ) -> Dict[str, Dict[str, float]]:
        """
        Calculate and save routes for all specified weight options.

        Parameters:
            final_gdf: GeoDataFrame containing edge data.
            weight_options: List of weight options to use for route calculation.
            output_dir: Directory for the generated route GeoPackages.

        Returns:
            Route statistics keyed by weight option.
        """
        self.G = ox.project_graph(self.G, to_crs=self.projection_code)
        self.preprocess_data(final_gdf)
        print("Graph edges updated with 'adjusted_score' and 'length' attributes.")

        route_statistics: Dict[str, Dict[str, float]] = {}
        os.makedirs(output_dir, exist_ok=True)

        for weight_option in weight_options:
            print(f"\nCalculating route using weight option: {weight_option}")

            self.weight_option = weight_option
            self.prepare_graph()

            route = self.calculate_route()
            route_line = self.get_route_geometry(route)

            filename = os.path.join(output_dir, f'route_{weight_option}.gpkg')
            self.save_route(route_line, filename=filename)

            stats = self.get_route_statistics(route)
            if stats:
                route_statistics[weight_option] = stats
                print(f"Route statistics for weight option '{weight_option}':")
                print(f"  Total length: {stats['total_length_m']:.2f} m")
                print(f"  Segments traversed: {stats['num_segments']}")
                print(f"  Sum of scores (per-segment): {stats['sum_adjusted_score']:.2f}")
                exposure = stats["exposure_length_weighted"]
                print(f"  Risk exposure (∑ score * length): {exposure:.3f}")
                print(f"  Avg score per segment: {stats['mean_score_per_segment']:.6f}")
                print(
                    "  Length-weighted mean perceived-unsafety score: "
                    f"{stats['length_weighted_mean_score']:.6f}"
                )
                safe_pct = stats["safe_distance_share"] * 100
                print(f"  Safe distance share (score ≤ threshold): {safe_pct:.1f}%")

        return route_statistics
