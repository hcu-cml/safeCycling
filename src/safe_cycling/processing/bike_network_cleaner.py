"""
Bike Network Cleaner - Cleans and normalizes OSM network data.
"""

from __future__ import annotations

import re
from typing import Any, List, Optional, Union

import geopandas as gpd
import pandas as pd

from safe_cycling.config import Config, load_config


class BikeNetworkCleaner:
    """Cleans and normalizes bike network data from OpenStreetMap."""

    def __init__(
        self,
        config: Optional[Config] = None,
        config_file: str = "config/network.ini",
    ):
        """
        Initialize the BikeNetworkCleaner.

        Parameters:
            config: Pre-loaded Config object. If None, loads from config_file.
            config_file: Path to configuration file (used if config is None).
        """
        self.config = config if config is not None else load_config(config_file)

        # Get cleaning configuration
        self.max_width_threshold = self.config.cleaning.max_width_threshold
        self.max_lanes_threshold = self.config.cleaning.max_lanes_threshold
        self.maxspeed_for_living_street = self.config.cleaning.maxspeed_for_living_street
        self.none_speed_replacement = self.config.cleaning.none_speed_replacement

        # Additional defaults
        self.width_threshold_for_two_lanes = 5.5
        self.default_maxspeed_residential = 50.0
        self.default_maxspeed_secondary = 50.0

        self.highway_list_for_lanes = [
            'motorway', 'trunk', 'primary', 'secondary',
            'tertiary', 'unclassified', 'residential', 'living_street'
        ]

        self.cols_numeric = ['u', 'v', 'key', 'maxspeed', 'lanes', 'width', 'length']

    def clean_edges(self, edges_gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """
        Clean and process the data in a GeoDataFrame.

        Parameters:
            edges_gdf: The GeoDataFrame to be cleaned.

        Returns:
            The cleaned GeoDataFrame.
        """
        self._process_non_geometry_columns(edges_gdf)
        edges_gdf = self._normalize_highway_and_bicycle(edges_gdf)
        edges_gdf['width'] = edges_gdf['width'].apply(self._process_width_cm)
        self._process_numeric_columns(edges_gdf)
        self._set_speed_limit_for_residential_and_tertiary(edges_gdf)
        self._set_maxwidth(edges_gdf)
        self._set_maxlanes(edges_gdf)
        self._set_lanes_based_on_conditions(edges_gdf)
        self._set_maxspeed_for_living_streets(edges_gdf)

        return edges_gdf

    def _process_non_geometry_columns(self, gdf: gpd.GeoDataFrame) -> None:
        """Process non-geometry columns by converting lists to strings."""
        non_geometry_cols = [col for col in gdf.columns if col != gdf.geometry.name]

        def process_value(value: Any) -> str:
            if isinstance(value, list):
                return ', '.join(map(str, value))
            return str(value) if value is not None else ''

        for col in non_geometry_cols:
            gdf[col] = gdf[col].apply(process_value)

    def _process_width_cm(self, x: Any) -> Union[float, Any]:
        """
        Convert 'width' values to meters, handling different units.

        Parameters:
            x: Value of the 'width' column.

        Returns:
            Processed width value in meters.
        """
        if isinstance(x, str):
            units = {'cm': 0.01, 'm': 1, 'ft': 0.3048}
            parts = x.strip('[]').split(',')
            max_width = 0.0

            for part in parts:
                try:
                    value_unit = part.strip().split()
                    value = float(value_unit[0])
                    unit = value_unit[1] if len(value_unit) > 1 else 'm'
                    multiplier = units.get(unit.lower())
                    if multiplier:
                        width_in_meters = value * multiplier
                        if width_in_meters > max_width:
                            max_width = width_in_meters
                except (ValueError, IndexError):
                    continue

            return max_width if max_width > 0 else x
        return x

    def _process_numeric_columns(self, gdf: gpd.GeoDataFrame) -> None:
        """Process numeric columns in the GeoDataFrame."""
        for col in self.cols_numeric:
            gdf[col] = gdf[col].apply(
                lambda x: x.strip('[]').split(',') if isinstance(x, str) else [x]
            )

            if col == 'maxspeed':
                self._replace_maxspeed_none(gdf)
                gdf[col] = gdf[col].apply(lambda lst: [self._mph_to_kmh(v) for v in lst])

            gdf[col] = gdf.apply(
                lambda row: max(row[col]) if isinstance(row[col], list) else row[col],
                axis=1
            )

        gdf[self.cols_numeric] = gdf[self.cols_numeric].apply(
            pd.to_numeric, errors='coerce'
        ).fillna(0)

    def _replace_maxspeed_none(self, gdf: gpd.GeoDataFrame) -> None:
        """Replace 'none' values in the 'maxspeed' column."""
        def replace_none(value: List[str]) -> List[str]:
            return [v if v != 'none' else str(self.none_speed_replacement) for v in value]
        gdf['maxspeed'] = gdf['maxspeed'].apply(replace_none)

    def _mph_to_kmh(self, x: Any) -> float:
        """Convert miles per hour to kilometers per hour."""
        if isinstance(x, str):
            if 'mph' in x:
                try:
                    mph_value = float(x.strip().split()[0])
                    return mph_value * 1.60934
                except ValueError:
                    return self.none_speed_replacement
            else:
                try:
                    return float(x)
                except ValueError:
                    return self.none_speed_replacement
        elif isinstance(x, (int, float)):
            return float(x)
        return self.none_speed_replacement

    def _set_maxwidth(self, gdf: gpd.GeoDataFrame) -> None:
        """Adjust 'width' values exceeding the maximum threshold."""
        gdf.loc[gdf['width'] > self.max_width_threshold, 'width'] /= 100

    def _set_maxlanes(self, gdf: gpd.GeoDataFrame) -> None:
        """Cap 'lanes' values at the maximum threshold."""
        gdf.loc[gdf['lanes'] > self.max_lanes_threshold, 'lanes'] = 1

    def _set_lanes_based_on_conditions(self, gdf: gpd.GeoDataFrame) -> None:
        """Set 'lanes' values based on specific conditions."""
        conditions_1_lane = (gdf['lanes'] == 0) & (gdf['highway'].isin(self.highway_list_for_lanes))
        conditions_2_lanes = conditions_1_lane & (
            gdf["width"] >= self.width_threshold_for_two_lanes
        )

        gdf.loc[conditions_1_lane, 'lanes'] = 1
        gdf.loc[conditions_2_lanes, 'lanes'] = 2

    def _set_maxspeed_for_living_streets(self, gdf: gpd.GeoDataFrame) -> None:
        """Set 'maxspeed' values for 'living_street' to a specified value."""
        gdf.loc[gdf['highway'] == 'living_street', 'maxspeed'] = self.maxspeed_for_living_street

    def _set_speed_limit_for_residential_and_tertiary(self, gdf: gpd.GeoDataFrame) -> None:
        """Set default speed limits for certain highway types where 'maxspeed' is 0."""
        gdf.loc[
            (gdf['highway'] == 'residential') & (gdf['maxspeed'] == 0),
            'maxspeed'
        ] = self.default_maxspeed_residential
        gdf.loc[
            (gdf['highway'] == 'secondary') & (gdf['maxspeed'] == 0),
            'maxspeed'
        ] = self.default_maxspeed_secondary

    def _to_str_or_na(self, s: Any) -> Union[str, pd.NA]:
        """Return a cleaned string or NA when value is missing-like."""
        if s is None or s is pd.NA:
            return pd.NA
        if isinstance(s, float) and pd.isna(s):
            return pd.NA
        try:
            s_str = str(s).strip()
        except Exception:
            return pd.NA

        if s_str == "":
            return pd.NA

        lowered = s_str.lower()
        if lowered in {"nan", "none", "null"}:
            return pd.NA

        return s_str

    def _first_token(self, s: Any) -> Union[str, pd.NA]:
        """
        Normalize strings that may look like '[a, b]', 'a,b', 'a; b'.
        Returns the first meaningful token (lowercased), or NA.
        """
        s = self._to_str_or_na(s)
        if s is pd.NA:
            return pd.NA

        s = s.strip("[]")
        parts = re.split(r"[;,]", s)
        parts = [p.strip().strip("'\"").lower() for p in parts if p.strip() != ""]

        if not parts:
            return pd.NA
        return parts[0]

    def _normalize_highway_and_bicycle(self, gdf: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
        """
        Normalize key OSM tags so downstream rules work reliably.
        - highway: take first token, lowercase
        - bicycle: lowercase, map empty markers to NA, handle 'dismount', list values
        """
        if 'highway' not in gdf.columns:
            gdf['highway'] = pd.Series(pd.NA, index=gdf.index)
        if 'bicycle' not in gdf.columns:
            gdf['bicycle'] = pd.Series(pd.NA, index=gdf.index)

        gdf['highway'] = gdf['highway'].apply(self._first_token)

        def norm_bicycle(val: Any) -> Union[str, pd.NA]:
            raw = self._to_str_or_na(val)
            if raw is pd.NA:
                return pd.NA
            s = raw.strip("[]").lower()

            tokens = [t.strip().strip("'\"") for t in re.split(r"[;,]", s) if t.strip() != ""]
            tokens = [t for t in tokens if t not in {"none", "null", "nan", "na"}]

            if not tokens:
                return pd.NA

            if any(t in {"no", "dismount"} for t in tokens):
                return "dismount" if "dismount" in tokens else "no"

            return tokens[0]

        gdf['bicycle'] = gdf['bicycle'].apply(norm_bicycle)

        return gdf
