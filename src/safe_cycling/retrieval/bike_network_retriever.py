"""
Bike Network Retriever - Retrieves cycling infrastructure from OpenStreetMap.
"""

from __future__ import annotations

from typing import Optional, Tuple, Union

import geopandas as gpd
import networkx as nx
import osmnx as ox

from safe_cycling.config import Config, load_config


class BikeNetworkRetriever:
    """Retrieves bike network data from OpenStreetMap using OSMnx."""

    def __init__(
        self,
        config: Optional[Config] = None,
        config_file: str = "config/network.ini",
    ):
        """
        Initialize the BikeNetworkRetriever.

        Parameters:
            config: Pre-loaded Config object. If None, loads from config_file.
            config_file: Path to configuration file (used if config is None).
        """
        self.config = config if config is not None else load_config(config_file)
        self.useful_tags = self.config.osmnx.useful_tags
        self.projection_code = self.config.osmnx.projection_code
        self.location = self.config.location.location
        self.bbox = self.config.location.bbox
        self._configure_osmnx()

    def _configure_osmnx(self) -> None:
        """Configure OSMnx settings based on the useful tags."""
        ox.settings.useful_tags_way = self.useful_tags
        ox.settings.use_cache = True
        ox.settings.log_console = True

    def get_bike_network(
        self,
        location: Optional[Union[str, Tuple[float, float, float, float]]] = None,
        simplify: bool = False
    ) -> nx.Graph:
        """
        Retrieve a road network graph for a specified location.

        Parameters:
            location: Place name or bounding box (north, south, east, west).
                     If None, uses location from configuration.
            simplify: Whether to simplify the network topology.

        Returns:
            The projected bike network graph.

        Raises:
            ValueError: If no location is specified or retrieval fails.
        """
        if location is None:
            if self.bbox:
                location = tuple(self.bbox)
            elif self.location:
                location = self.location
            else:
                raise ValueError("No location specified in config or provided to get_bike_network.")

        try:
            if isinstance(location, (tuple, list)):
                if len(location) != 4:
                    raise ValueError(
                        f"Bounding box must have 4 coordinates (N, S, E, W) – got {location}"
                    )
                north, south, east, west = map(float, location)
                bbox_tuple = (west, south, east, north)
                G_nx = ox.graph.graph_from_bbox(
                    bbox=bbox_tuple,
                    network_type="all",
                    simplify=simplify,
                    retain_all=True,
                )
            else:
                G_nx = ox.graph.graph_from_place(
                    location,
                    network_type="all",
                    simplify=simplify,
                    retain_all=True,
                )

            bike_network_nx = ox.project_graph(G_nx, to_crs=self.projection_code)
            return bike_network_nx

        except KeyError as e:
            raise ValueError(f"Error getting graph for location {location}: {e}") from e

    def graph_to_gdfs(
        self,
        bike_network_nx: nx.Graph
    ) -> Tuple[gpd.GeoDataFrame, gpd.GeoDataFrame]:
        """
        Convert a NetworkX graph to GeoDataFrames.

        Parameters:
            bike_network_nx: The NetworkX graph to convert.

        Returns:
            Tuple of (nodes_gdf, edges_gdf).
        """
        nodes_gdf, edges_gdf = ox.convert.graph_to_gdfs(
            bike_network_nx,
            nodes=True,
            edges=True,
            fill_edge_geometry=True,
            node_geometry=True
        )

        edges_gdf = edges_gdf.reset_index()
        nodes_gdf = nodes_gdf.reset_index()

        return nodes_gdf, edges_gdf
