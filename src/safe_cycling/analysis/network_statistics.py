"""
Network Statistics - Calculates safety statistics of the bike network.
"""

from __future__ import annotations

import os
from typing import Any, Dict, Optional

import geopandas as gpd
import pandas as pd

from safe_cycling.config import Config, load_config


class NetworkStatistics:
    """Calculates summary statistics for a scored bike network."""

    def __init__(
        self,
        config: Optional[Config] = None,
        config_file: str = "config/network.ini",
    ):
        """
        Initialize the NetworkStatistics class.

        Parameters:
        - config: Pre-loaded Config object. If None, loads from config_file.
        - config_file: Path to configuration file (used if config is None).
        """
        if config is None:
            self.config = load_config(config_file)
        else:
            self.config = config

        self.length_column = "length"
        self.score_column = self.config.routing.weight_column

    def calculate_statistics(self, gdf: gpd.GeoDataFrame) -> Dict[str, float]:
        """
        Calculate summary cycling-safety statistics on routable segments.

        Parameters:
        - gdf (GeoDataFrame): GeoDataFrame containing scored edges with
          ``length`` and ``adjusted_score`` (or configured score column).

        Returns:
        - stats (dict): Dictionary of computed network safety metrics.
        """
        # 1. Filter out segments of type 'push_lane' or 'banned_lane'
        push_lane_mask = (
            gdf.get("push_lane", 0).astype(bool) if "push_lane" in gdf.columns else False
        )
        banned_lane_mask = (
            gdf.get("banned_lane", 0).astype(bool) if "banned_lane" in gdf.columns else False
        )

        gdf_filtered = gdf[~(push_lane_mask | banned_lane_mask)].copy()

        # Handle case where no segments pass filter
        if len(gdf_filtered) == 0:
            return {
                "total_length": 0.0,
                "total_segments": 0,
                "average_score": float('nan'),
                "length_weighted_average_score": float('nan'),
                "count_0_0.2": 0,
                "count_0.2_0.4": 0,
                "count_0.4_0.6": 0,
                "count_0.6_0.8": 0,
                "count_0.8_1.0": 0,
                "pct_segments_score_below_0.5": float('nan'),
                "pct_length_score_below_0.5": float('nan'),
                "score_std_dev": float('nan'),
                "avg_score_worst_10pct": float('nan'),
                "pct_segments_score_above_0.8": float('nan'),
            }

        # 2. Calculate total road length
        total_length = gdf_filtered[self.length_column].sum()
        total_segments = len(gdf_filtered)

        # 3. Handle score columns
        if self.score_column not in gdf_filtered.columns:
            print(
                f"Warning: {self.score_column} not found in the GeoDataFrame. "
                "Adding default score of 0."
            )
            gdf_filtered[self.score_column] = 0.0

        average_score = gdf_filtered[self.score_column].mean()

        # Length-weighted average score
        length_weighted_average_score = (
            (gdf_filtered[self.score_column] * gdf_filtered[self.length_column]).sum()
            / gdf_filtered[self.length_column].sum()
        ) if total_length > 0 else float('nan')

        # 4. Count number of segments in each score range
        scores = gdf_filtered[self.score_column]
        bin_0_2 = gdf_filtered[(scores > 0.0) & (scores <= 0.2)].shape[0]
        bin_2_4 = gdf_filtered[(scores > 0.2) & (scores <= 0.4)].shape[0]
        bin_4_6 = gdf_filtered[(scores > 0.4) & (scores <= 0.6)].shape[0]
        bin_6_8 = gdf_filtered[(scores > 0.6) & (scores <= 0.8)].shape[0]
        bin_8_1 = gdf_filtered[(scores > 0.8) & (scores <= 1.0)].shape[0]

        # Derived metrics
        num_low_score_segments = gdf_filtered[scores < 0.5].shape[0]
        pct_low_score_segments = (
            (num_low_score_segments / total_segments) * 100 if total_segments > 0 else 0
        )

        low_score_length = gdf_filtered[scores < 0.5][self.length_column].sum()
        pct_low_score_length = (
            (low_score_length / total_length) * 100 if total_length > 0 else 0
        )

        std_score = scores.std()

        # Average score of worst 10%
        threshold_10pct = int(0.1 * total_segments)
        sorted_scores = scores.sort_values(ascending=False)
        worst_10pct_score = (
            sorted_scores.head(threshold_10pct).mean()
            if threshold_10pct > 0
            else float("nan")
        )

        # High score segments
        high_score_count = gdf_filtered[scores > 0.8].shape[0]
        pct_high_score_segments = (
            (high_score_count / total_segments) * 100 if total_segments > 0 else 0
        )

        stats = {
            "total_length": total_length,
            "total_segments": total_segments,
            "average_score": average_score,
            "length_weighted_average_score": length_weighted_average_score,
            "count_0_0.2": bin_0_2,
            "count_0.2_0.4": bin_2_4,
            "count_0.4_0.6": bin_4_6,
            "count_0.6_0.8": bin_6_8,
            "count_0.8_1.0": bin_8_1,
            "pct_segments_score_below_0.5": pct_low_score_segments,
            "pct_length_score_below_0.5": pct_low_score_length,
            "score_std_dev": std_score,
            "avg_score_worst_10pct": worst_10pct_score,
            "pct_segments_score_above_0.8": pct_high_score_segments,
        }

        return stats

    def save_statistics_to_csv(self, gdf: gpd.GeoDataFrame, location: Optional[str] = None,
                               bbox: Optional[list] = None,
                               sanitize_location_name: Optional[Any] = None,
                               output_folder: str = "created_networks"):
        """
        Calculate network statistics and save them to a CSV file.
        """
        # 1. Calculate stats
        stats_dict = self.calculate_statistics(gdf)

        # 3. Construct a filename
        if sanitize_location_name and location:
            safe_location = sanitize_location_name(location)
        elif bbox:
            safe_location = f"{bbox[0]:.5f}_{bbox[1]:.5f}_{bbox[2]:.5f}_{bbox[3]:.5f}"
        else:
            safe_location = "bike_network"

        filename = f"{safe_location}_network_statistics.csv"
        if not os.path.exists(output_folder):
            os.makedirs(output_folder)
        fullpath = os.path.join(output_folder, filename)

        # 4. Save
        stats_df = pd.DataFrame([stats_dict])
        stats_df.to_csv(fullpath, index=False)

        print(f"Network statistics saved to '{fullpath}'.")
