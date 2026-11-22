"""
Infrastructure Classifier - Classifies cycling infrastructure and extracts safety indicators.
"""

from __future__ import annotations

from typing import Optional

import geopandas as gpd
import pandas as pd

from safe_cycling.config import Config, load_config


class InfrastructureClassifier:
    """Classifies road segments by cycling infrastructure type and extracts safety indicators."""

    def __init__(
        self,
        config: Optional[Config] = None,
        config_file: str = "config/network.ini",
    ):
        """
        Initialize the InfrastructureClassifier.

        Parameters:
            config: Pre-loaded Config object. If None, loads from config_file.
            config_file: Path to configuration file (used if config is None).
        """
        self.config = config if config is not None else load_config(config_file)
        self.buffer_distance = self.config.scoring.buffer_distance
        self.split_edges_at_crossings = getattr(
            self.config.scoring, "split_edges_at_crossings", True
        )

    def extract_lane_indicator(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Extract lane count as a numeric indicator."""
        try:
            gdf['lane_score'] = gdf['lanes'].fillna(0).astype(float)
            self._log_success("Lane indicator extraction")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error extracting lane indicator: {e}") from e
        return gdf

    def extract_speed_indicator(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Extract normalized speed limit as a numeric indicator."""
        try:
            gdf['maxspeed_score'] = pd.to_numeric(
                gdf['maxspeed'], errors='coerce'
            ).fillna(0).astype(float) / 100
            self._log_success("Speed indicator extraction")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error extracting speed indicator: {e}") from e
        return gdf

    def detect_street_parking(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Detect presence of on-street parking from OSM attributes."""
        try:
            parking_columns = [
                'parking:lane:both:parallel', 'parking:lane:left:parallel',
                'parking:lane:right:parallel', 'parking:lane:both',
                'parking:lane:left', 'parking:lane:right',
                'parking:both', 'parking:left', 'parking:right',
            ]

            parking_styles = [
                'marked', 'separate', 'parallel', 'on_street', 'diagonal',
                'half_on_kerb', 'on_kerb', 'street_side', 'perpendicular',
                'painted_area_only', 'lane', 'shoulder', 'separate', 'yes'
            ]

            default_column = pd.Series(False, index=gdf.index)
            for col in parking_columns:
                if col not in gdf.columns:
                    gdf[col] = default_column

            gdf['has_parking'] = gdf[parking_columns].isin(parking_styles).any(axis=1).astype(int)
            self._log_success("Street parking detection")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error detecting street parking: {e}") from e
        return gdf

    def detect_crossings(
        self,
        gdf: gpd.GeoDataFrame,
        nodes_gdf: gpd.GeoDataFrame,
        split_edges: Optional[bool] = None,
    ) -> gpd.GeoDataFrame:
        """
        Detect road segments near pedestrian/cycling crossings.

        When ``split_edges`` is True (legacy research mode), splits edges at
        crossing buffer boundaries and marks segments within the buffer zone
        with ``is_crossing=1``.
        When ``split_edges`` is False (GraphHopper-compatible unsplit mode),
        preserves original edge geometries and topology while computing
        ``crossing_length_m``, ``crossing_ratio``, and ``is_crossing``.

        Parameters:
            gdf: Edges GeoDataFrame.
            nodes_gdf: Nodes GeoDataFrame containing crossing nodes.
            split_edges: Override ``config.scoring.split_edges_at_crossings``.

        Returns:
            GeoDataFrame with crossing indicators added.
        """
        if split_edges is None:
            split_edges = self.split_edges_at_crossings

        try:
            crossing_nodes = nodes_gdf[nodes_gdf['highway'] == 'crossing'].copy()
            if crossing_nodes.empty:
                result = gdf.copy()
                result['is_crossing'] = 0
                result['crossing_length_m'] = 0.0
                result['crossing_ratio'] = 0.0
                return result

            crossing_nodes['geometry'] = crossing_nodes.geometry.buffer(self.buffer_distance)

            crossing_union = (
                crossing_nodes.geometry.union_all()
                if hasattr(crossing_nodes.geometry, "union_all")
                else crossing_nodes.unary_union
            )

            if not split_edges:
                result = gdf.copy()
                result['is_crossing'] = 0
                result['crossing_length_m'] = 0.0
                result['crossing_ratio'] = 0.0

                possible_matches_index = list(result.sindex.intersection(crossing_union.bounds))
                if possible_matches_index:
                    matched_geoms = result.iloc[possible_matches_index].geometry
                    crossing_geom_lengths = (
                        matched_geoms.intersection(crossing_union).length.astype(float)
                    )
                    geom_lengths = matched_geoms.length.astype(float)
                    safe_geom_lengths = geom_lengths.where(geom_lengths > 0.0, 1.0)
                    ratios = (crossing_geom_lengths / safe_geom_lengths).clip(0.0, 1.0)

                    if 'length' in result.columns:
                        edge_lengths = pd.to_numeric(
                            result.iloc[possible_matches_index]['length'], errors='coerce'
                        ).fillna(geom_lengths).astype(float)
                        edge_lengths = edge_lengths.where(edge_lengths > 0.0, geom_lengths)
                    else:
                        edge_lengths = geom_lengths

                    crossing_lengths_m = (ratios * edge_lengths).clip(lower=0.0)

                    result.iloc[
                        possible_matches_index, result.columns.get_loc('crossing_length_m')
                    ] = crossing_lengths_m.to_numpy()
                    result.iloc[
                        possible_matches_index, result.columns.get_loc('crossing_ratio')
                    ] = ratios.to_numpy()
                    result.iloc[
                        possible_matches_index, result.columns.get_loc('is_crossing')
                    ] = (crossing_geom_lengths > 0.0).astype(int).to_numpy()

                self._log_success("Crossing detection (unsplit length-weighted)")
                return result

            crossing_area_gdf = gpd.GeoDataFrame(geometry=[crossing_union], crs=gdf.crs)

            # Ensure unique index for safe dropping
            gdf = gdf.reset_index(drop=True)

            # FAST PRE-FILTER: Only overlay geometries that intersect the bounding box of crossings
            possible_matches_index = list(gdf.sindex.intersection(crossing_union.bounds))
            possible_matches = gdf.iloc[possible_matches_index].copy()
            reliable_non_matches = gdf.drop(possible_matches.index).copy()

            if possible_matches.empty:
                gdf['is_crossing'] = 0
                gdf['crossing_length_m'] = 0.0
                gdf['crossing_ratio'] = 0.0
                return gdf

            inside = gpd.overlay(possible_matches, crossing_area_gdf, how='intersection')
            inside['is_crossing'] = 1

            outside = gpd.overlay(possible_matches, crossing_area_gdf, how='difference')
            outside['is_crossing'] = 0

            reliable_non_matches['is_crossing'] = 0

            result = pd.concat([inside, outside, reliable_non_matches], ignore_index=True)
            result = result.loc[result.geometry.notnull()].copy()
            result["crossing_ratio"] = result["is_crossing"].astype(float)
            result["crossing_length_m"] = (
                result.geometry.length.astype(float) * result["crossing_ratio"]
            )

            self._log_success("Crossing detection")
            return result

        except Exception as e:
            raise ValueError(f"Error detecting crossings: {e}") from e

    def classify_independent_lane(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Classify segments as independent cycling lanes (cycleways, designated paths)."""
        try:
            conditions = (
                (gdf['highway'] == 'cycleway') |
                ((gdf['highway'] == 'path') & (gdf.get('bicycle') == 'designated')) |
                ((gdf['highway'].isin(['residential', 'service'])) &
                 (gdf.get('bicycle') == 'designated') & (gdf.get('foot') == 'designated')) |
                ((gdf['highway'] == 'track') &
                 (gdf.get('bicycle') == 'designated') & (gdf.get('foot') == 'designated')) |
                ((gdf['highway'] == 'footway') & (gdf.get('bicycle').isin(['yes', 'designated']))) |
                ((gdf['highway'].isin(['track', 'service', 'path'])) &
                 (gdf.get('bicycle') == 'yes') & (gdf.get('foot') == 'yes')) |
                (gdf.get('bicycle_road') == 'yes') |
                ((gdf['highway'] == 'path') & (gdf.get('bicycle') == 'yes'))
            )
            gdf['independent_lane'] = conditions.astype(int)
            self._log_success("Independent lane classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error classifying independent lanes: {e}") from e
        return gdf

    def classify_separated_lane(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Classify segments with physically separated cycling lanes."""
        try:
            conditions = (
                (gdf.get('cycleway:right') == 'track') |
                (gdf.get('bicycle') == 'use_sidepath') |
                ((gdf.get('bicycle') == 'yes') &
                 (gdf.get('cycleway:right') == 'separate') &
                 (gdf.get('sidewalk:right') == 'separate')) |
                (gdf.get('sidewalk:right:bicycle') == 'yes') |
                (gdf.get('cycleway').isin(['track', 'separate'])) |
                (gdf.get('cycleway:both').isin(['track', 'separate'])) |
                (gdf.get('cycleway:right') == 'separate')
            )
            gdf['separated_lane'] = conditions.astype(int)
            self._log_success("Separated lane classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error classifying separated lanes: {e}") from e
        return gdf

    def classify_cycle_lane(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Classify segments with dedicated on-road cycle lanes (painted markings)."""
        try:
            conditions = (
                ((gdf.get('cycleway:right') == 'lane') |
                 (gdf.get('cycleway:right:lane') == 'exclusive')) |
                ((gdf.get('cycleway:both') == 'lane') |
                 (gdf.get('cycleway:both:lane') == 'exclusive')) |
                ((gdf.get('cycleway:right') == 'lane') &
                 (gdf.get('cycleway:right:lane') != 'advisory')) |
                (gdf.get('cycleway:right:bicycle') == 'exclusive') |
                (gdf.get('cycleway') == 'lane') |
                (gdf.get('cycleway:right:lane') == 'exclusive')
            )
            gdf['cycle_lane'] = conditions.astype(int)
            self._log_success("Cycle lane classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error classifying cycle lanes: {e}") from e
        return gdf

    def classify_safety_lane(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Classify segments with advisory/safety lanes (shared bus lanes, advisory markings)."""
        try:
            conditions = (
                ((gdf.get('cycleway:right') == 'lane') &
                 (gdf.get('cycleway:right:lane') == 'advisory')) |
                ((gdf.get('cycleway:both') == 'lane') &
                 (gdf.get('cycleway:both:lane') == 'advisory')) |
                (gdf.get('cycleway:right') == 'share_busway')
            )
            gdf['safety_lane'] = conditions.astype(int)
            self._log_success("Safety lane classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error classifying safety lanes: {e}") from e
        return gdf

    def classify_push_lane(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Classify segments where cyclists must dismount and walk."""
        try:
            conditions = (
                ((gdf.get('highway') == 'footway') & (gdf.get('bicycle').isna())) |
                ((gdf.get('highway') == 'path') & (gdf.get('bicycle').isna())) |
                ((gdf.get('highway') == 'footway') & (gdf.get('bicycle') == 'no')) |
                ((gdf.get('highway') == 'path') & (gdf.get('bicycle') == 'no')) |
                (gdf.get('highway') == 'steps')
            )
            gdf['push_lane'] = conditions.astype(int)
            self._log_success("Push lane classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error classifying push lanes: {e}") from e
        return gdf

    def classify_banned_lane(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Classify segments where cycling is prohibited."""
        try:
            conditions = (
                ((gdf.get('bicycle') == 'no') & (gdf.get('banned_lane') != 1)) |
                (gdf.get('highway').isin(['motorway', 'motorway_link'])) |
                (gdf.get('motorroad') == 'yes') |
                (gdf.get('highway') == 'corridor')
            )
            gdf['banned_lane'] = conditions.astype(int)
            self._log_success("Banned lane classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error classifying banned lanes: {e}") from e
        return gdf

    def classify_shared_lane(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """Classify segments with no dedicated cycling infrastructure (shared with traffic)."""
        try:
            conditions = (
                (gdf['independent_lane'] != 1) &
                (gdf['separated_lane'] != 1) &
                (gdf['cycle_lane'] != 1) &
                (gdf['safety_lane'] != 1) &
                (gdf['banned_lane'] != 1) &
                (gdf['push_lane'] != 1)
            )
            gdf['shared_lane'] = conditions.astype(int)
            self._log_success("Shared lane classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error classifying shared lanes: {e}") from e
        return gdf

    def normalize_lane_indicator(
        self,
        gdf: gpd.GeoDataFrame,
        column: str = 'lane_score'
    ) -> gpd.GeoDataFrame:
        """Apply min-max normalization to a numeric indicator column."""
        try:
            if column not in gdf.columns:
                raise ValueError(f"Column '{column}' not found")

            min_val = gdf[column].min()
            max_val = gdf[column].max()

            if min_val == max_val:
                raise ValueError("Min and max values are equal; cannot normalize")

            normalized_column = f"{column}_normalized"
            gdf[normalized_column] = (gdf[column] - min_val) / (max_val - min_val)

            self._log_success(f"{column} normalization")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error during normalization: {e}") from e
        return gdf

    def _log_success(self, operation: str) -> None:
        """Log successful completion of an operation."""
        print(f"{operation} completed successfully.")

    def classify_infrastructure(
        self,
        gdf: gpd.GeoDataFrame,
        nodes_gdf: gpd.GeoDataFrame
    ) -> gpd.GeoDataFrame:
        """
        Run complete infrastructure classification pipeline.

        Extracts safety indicators and classifies each road segment by
        cycling infrastructure type.

        Parameters:
            gdf: Edges GeoDataFrame with OSM attributes.
            nodes_gdf: Nodes GeoDataFrame (for crossing detection).

        Returns:
            GeoDataFrame with all indicators and classifications added.
        """
        try:
            # Extract safety indicators
            gdf = self.extract_lane_indicator(gdf)
            gdf = self.extract_speed_indicator(gdf)
            gdf = self.detect_street_parking(gdf)
            gdf = self.detect_crossings(gdf, nodes_gdf)

            # Classify infrastructure types
            gdf = self.classify_independent_lane(gdf)
            gdf = self.classify_separated_lane(gdf)
            gdf = self.classify_cycle_lane(gdf)
            gdf = self.classify_safety_lane(gdf)
            gdf = self.classify_push_lane(gdf)
            gdf = self.classify_banned_lane(gdf)
            gdf = self.classify_shared_lane(gdf)

            # Normalize lane indicator
            gdf = self.normalize_lane_indicator(gdf, 'lane_score')

            self._log_success("Infrastructure classification")
        except (KeyError, ValueError) as e:
            raise ValueError(f"Error during infrastructure classification: {e}") from e

        return gdf
