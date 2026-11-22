"""
Centralized configuration management for Safe Cycling.

This module provides type-safe configuration loading from config.ini files.
"""

from __future__ import annotations

import ast
import configparser
import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import List, Optional, Tuple


@dataclass
class OSMnxConfig:
    """OSMnx-related configuration."""
    useful_tags: List[str] = field(default_factory=list)
    projection_code: str = "EPSG:25832"


@dataclass
class LocationConfig:
    """Location configuration - either a place name or bounding box."""
    location: Optional[str] = None
    bbox: Optional[Tuple[float, float, float, float]] = None  # (north, south, east, west)


@dataclass
class CachingConfig:
    """Caching configuration."""
    load_cached_network: bool = True


@dataclass
class CleaningConfig:
    """Network cleaning configuration."""
    max_width_threshold: float = 25.0
    max_lanes_threshold: int = 8
    maxspeed_for_living_street: int = 7
    none_speed_replacement: int = 130


@dataclass
class ScoringConfig:
    """Scoring configuration."""
    buffer_distance: float = 20.0
    split_edges_at_crossings: bool = True


@dataclass
class AdjustmentConfig:
    """Score adjustment configuration."""
    training_data_file: str = "data/model/adjustment_training_data.csv"
    bike_path_types: List[str] = field(
        default_factory=lambda: [
            "cycle_lane",
            "safety_lane",
            "separated_lane",
            "shared_lane",
        ]
    )
    model_spec: str = "pooled_lane_ols"
    adjusted_score_settings: dict = field(default_factory=dict)
    print_metrics: bool = True
    generate_plots: bool = True
    recalculate_model: bool = False


@dataclass
class RoutingConfig:
    """Routing configuration."""
    network_file: str = "bike_network_scored.gpkg"
    weight_column: str = "adjusted_score"
    start_pos: Optional[Tuple[float, float]] = None  # (lat, lon)
    end_pos: Optional[Tuple[float, float]] = None  # (lat, lon)
    weight_options: List[str] = field(
        default_factory=lambda: ["adjusted_score", "length", "adjusted_score_length"]
    )
    calculate_routes: bool = True


@dataclass
class Config:
    """Main configuration container holding all sub-configs."""
    osmnx: OSMnxConfig = field(default_factory=OSMnxConfig)
    location: LocationConfig = field(default_factory=LocationConfig)
    caching: CachingConfig = field(default_factory=CachingConfig)
    cleaning: CleaningConfig = field(default_factory=CleaningConfig)
    scoring: ScoringConfig = field(default_factory=ScoringConfig)
    adjustment: AdjustmentConfig = field(default_factory=AdjustmentConfig)
    routing: RoutingConfig = field(default_factory=RoutingConfig)

    # Path to the config file (for resolving relative paths)
    config_path: Path = field(default_factory=lambda: Path.cwd())


def _parse_tuple(value: str) -> Tuple[float, ...]:
    """Parse a comma-separated string into a tuple of floats."""
    return tuple(float(x.strip()) for x in value.split(","))


def _parse_adjusted_score_settings(settings_str: str) -> dict:
    """Parse 'lane_type:score, lane_type2:score2' into a dict."""
    result = {}
    if not settings_str:
        return result
    for pair in settings_str.split(","):
        pair = pair.strip()
        if ":" in pair:
            lane_type, score = pair.split(":")
            result[lane_type.strip()] = float(score.strip())
    return result


def load_config(config_file: str = "config/network.ini") -> Config:
    """
    Load configuration from an INI file.

    Parameters:
        config_file: Path to the configuration file.

    Returns:
        Config: Fully populated configuration object.
    """
    parser = configparser.ConfigParser()
    config_path = Path(config_file).resolve()
    parser.read(config_path)

    config = Config(config_path=config_path.parent)

    # OSMnx section
    if parser.has_section("OSMnx"):
        # Try to load tags from external JSON file first
        tags_file = config_path.parent / "osmnx_tags.json"
        if tags_file.exists():
            with open(tags_file, 'r') as f:
                config.osmnx.useful_tags = json.load(f)
        else:
            # Fallback to reading from config.ini
            tags_str = parser.get("OSMnx", "useful_tags", fallback="[]")
            config.osmnx.useful_tags = ast.literal_eval(tags_str)

        config.osmnx.projection_code = parser.get("OSMnx", "projection_code", fallback="EPSG:25832")

    # Location section
    if parser.has_section("Location"):
        config.location.location = parser.get("Location", "location", fallback=None)
        bbox_str = parser.get("Location", "bbox", fallback=None)
        if bbox_str:
            config.location.bbox = ast.literal_eval(bbox_str)

    # Caching section
    if parser.has_section("Caching"):
        config.caching.load_cached_network = parser.getboolean(
            "Caching", "load_cached_network", fallback=True
        )

    # Cleaning section
    if parser.has_section("Cleaning"):
        config.cleaning.max_width_threshold = parser.getfloat(
            "Cleaning", "max_width_threshold", fallback=25.0
        )
        config.cleaning.max_lanes_threshold = parser.getint(
            "Cleaning", "max_lanes_threshold", fallback=8
        )
        config.cleaning.maxspeed_for_living_street = parser.getint(
            "Cleaning", "maxspeed_for_living_street", fallback=7
        )
        config.cleaning.none_speed_replacement = parser.getint(
            "Cleaning", "none_speed_replacement", fallback=130
        )

    # Scoring section
    if parser.has_section("Scoring"):
        config.scoring.buffer_distance = parser.getfloat(
            "Scoring", "buffer_distance", fallback=20.0
        )
        config.scoring.split_edges_at_crossings = parser.getboolean(
            "Scoring", "split_edges_at_crossings", fallback=True
        )

    # Adjustment section
    if parser.has_section("Adjustment"):
        config.adjustment.training_data_file = parser.get(
            "Adjustment",
            "training_data_file",
            fallback="data/model/adjustment_training_data.csv",
        )
        bike_types_str = parser.get(
            "Adjustment",
            "bike_path_types",
            fallback="cycle_lane, safety_lane, separated_lane, shared_lane",
        )
        config.adjustment.bike_path_types = [t.strip() for t in bike_types_str.split(",")]
        config.adjustment.model_spec = parser.get(
            "Adjustment", "model_spec", fallback="pooled_lane_ols"
        )
        settings_str = parser.get("Adjustment", "adjusted_score_settings", fallback="")
        config.adjustment.adjusted_score_settings = _parse_adjusted_score_settings(settings_str)
        config.adjustment.print_metrics = parser.getboolean(
            "Adjustment", "print_metrics", fallback=True
        )
        config.adjustment.generate_plots = parser.getboolean(
            "Adjustment", "generate_plots", fallback=True
        )
        config.adjustment.recalculate_model = parser.getboolean(
            "Adjustment", "recalculate_model", fallback=False
        )

    # Routing section
    if parser.has_section("Routing"):
        config.routing.network_file = parser.get(
            "Routing", "network_file", fallback="bike_network_scored.gpkg"
        )
        config.routing.weight_column = parser.get(
            "Routing", "weight_column", fallback="adjusted_score"
        )

        start_str = parser.get("Routing", "start_pos", fallback=None)
        if start_str:
            config.routing.start_pos = _parse_tuple(start_str)

        end_str = parser.get("Routing", "end_pos", fallback=None)
        if end_str:
            config.routing.end_pos = _parse_tuple(end_str)

        weight_opts_str = parser.get(
            "Routing",
            "weight_options",
            fallback="adjusted_score, length, adjusted_score_length",
        )
        config.routing.weight_options = [opt.strip() for opt in weight_opts_str.split(",")]
        config.routing.calculate_routes = parser.getboolean(
            "Routing", "calculate_routes", fallback=True
        )

    return config
