"""
Safe Cycling CLI - Command-line interface for cycling infrastructure analysis.
"""

from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path

from safe_cycling.config import load_config


def sanitize_location_name(location: str) -> str:
    """Sanitize a location string for use in a filename."""
    sanitized = re.sub(r"[^\w\- ]", "", location)
    sanitized = sanitized.strip().replace(" ", "_").lower()
    return sanitized


def construct_filename(location: str | None, bbox: tuple | None) -> str:
    """Construct a filename based on location or bounding box."""
    if location:
        name = sanitize_location_name(location)
    elif bbox:
        name = f"{bbox[0]:.5f}_{bbox[1]:.5f}_{bbox[2]:.5f}_{bbox[3]:.5f}"
    else:
        name = "bike_network"
    return f"{name}_bike_network_scored.gpkg"


def analyze(args: argparse.Namespace) -> int:
    """Build and score a cycling network using the selected configuration."""
    import geopandas as gpd

    from safe_cycling.analysis import Adjustment
    from safe_cycling.analysis.network_statistics import NetworkStatistics
    from safe_cycling.processing import BikeNetworkCleaner, InfrastructureClassifier
    from safe_cycling.retrieval import BikeNetworkRetriever
    from safe_cycling.routing import RouteCalculator

    config_file = args.config

    if not Path(config_file).exists():
        print(f"Error: Config file '{config_file}' not found.")
        return 1

    config = load_config(config_file)

    # Override location if provided via CLI
    if args.location:
        config.location.location = args.location

    if args.recalculate_adjustments:
        config.adjustment.recalculate_model = True

    if getattr(args, "unsplit", False):
        config.scoring.split_edges_at_crossings = False
    elif getattr(args, "split_crossings", False):
        config.scoring.split_edges_at_crossings = True

    location = config.location.location
    bbox = config.location.bbox
    load_cached = config.caching.load_cached_network
    calculate_routes = config.routing.calculate_routes
    generate_plots = config.adjustment.generate_plots

    filename = construct_filename(location, bbox)
    cache_folder = "created_networks"
    os.makedirs(cache_folder, exist_ok=True)
    fullpath = os.path.join(cache_folder, filename)

    # Diagnostic plot output directory (only used when generate_plots = True)
    plot_base = os.path.join(cache_folder, "plots")
    if location:
        plot_output_dir = os.path.join(plot_base, sanitize_location_name(location))
    elif bbox:
        bbox_name = f"{bbox[0]:.5f}_{bbox[1]:.5f}_{bbox[2]:.5f}_{bbox[3]:.5f}"
        plot_output_dir = os.path.join(plot_base, bbox_name)
    else:
        plot_output_dir = plot_base

    # Instantiate retriever
    retriever = BikeNetworkRetriever(config=config)

    # STEP 1: Retrieve, Clean, and Classify
    if load_cached and os.path.exists(fullpath):
        print(f"Loading cached scored network from {fullpath}")
        edges_gdf_with_scores = gpd.read_file(fullpath, layer="bike_network_scored")
    else:
        print("Cached scored network not found; running full workflow...")
        bike_network_nx = retriever.get_bike_network(simplify=True)
        print("Successfully retrieved the bike network!")

        nodes_gdf, edges_gdf = retriever.graph_to_gdfs(bike_network_nx)
        print("Successfully converted the network to GeoDataFrames!")

        cleaner = BikeNetworkCleaner(config=config)
        edges_gdf_cleaned = cleaner.clean_edges(edges_gdf)
        print("Successfully cleaned the bike network edges!")

        classifier = InfrastructureClassifier(config=config)
        edges_gdf_with_scores = classifier.classify_infrastructure(edges_gdf_cleaned, nodes_gdf)
        print("Successfully classified infrastructure!")

        print(f"Saving scored network to cache at {fullpath}")
        edges_gdf_with_scores.to_file(fullpath, driver="GPKG", layer="bike_network_scored")
        nodes_gdf.to_file(fullpath, driver="GPKG", layer="bike_network_nodes")

    # STEP 2: Adjustment
    adjustment = Adjustment(config=config)
    edges_gdf_adjusted = adjustment.adjust_scores(
        edges_gdf_with_scores,
        generate_plots=generate_plots,
        output_dir=plot_output_dir
    )
    print("Adjusted scores successfully calculated!")
    if generate_plots:
        print(f"Adjustment diagnostic plots saved under: {plot_output_dir}")

    print("Calculating network statistics...")
    stats = NetworkStatistics(config=config)
    stats.save_statistics_to_csv(
        edges_gdf_adjusted,
        location=location,
        bbox=bbox,
        sanitize_location_name=sanitize_location_name,
        output_folder=cache_folder
    )

    # Save final network
    final_gdf = edges_gdf_adjusted
    final_gdf.to_file(fullpath, driver="GPKG", layer="bike_network_scored")
    print(f"Final network (with adjustments) saved to '{fullpath}'.")

    # STEP 4: Routing
    if calculate_routes:
        print("Routing is enabled. Calculating routes...")
        try:
            bike_network_nx
        except NameError:
            print("Retrieving bike network for routing...")
            bike_network_nx = retriever.get_bike_network(simplify=True)

        route_calculator = RouteCalculator(G=bike_network_nx, config=config)
        weight_options = config.routing.weight_options
        route_calculator.calculate_routes_for_all_weights(final_gdf, weight_options)
    else:
        print("Routing is disabled. Skipping route calculation.")

    print("\nAnalysis complete!")
    return 0


def route(args: argparse.Namespace) -> int:
    """Calculate a route between two points."""
    import geopandas as gpd

    from safe_cycling.retrieval import BikeNetworkRetriever
    from safe_cycling.routing import RouteCalculator

    config_file = args.config

    if not Path(config_file).exists():
        print(f"Error: Config file '{config_file}' not found.")
        return 1

    config = load_config(config_file)

    if args.location:
        config.location.location = args.location

    # Override start/end if provided via CLI
    if args.start:
        lat, lon = map(float, args.start.split(","))
        config.routing.start_pos = (lat, lon)
    if args.end:
        lat, lon = map(float, args.end.split(","))
        config.routing.end_pos = (lat, lon)

    print("Retrieving bike network...")
    retriever = BikeNetworkRetriever(config=config)
    bike_network_nx = retriever.get_bike_network(simplify=True)

    # Load scored network if available
    location = config.location.location
    bbox = config.location.bbox
    filename = construct_filename(location, bbox)
    fullpath = os.path.join("created_networks", filename)

    if os.path.exists(fullpath):
        print(f"Loading scored network from {fullpath}")
        final_gdf = gpd.read_file(fullpath, layer="bike_network_scored")
    else:
        print("No scored network found. Run 'safe-cycling analyze' first.")
        return 1

    weight_option = args.weight or "adjusted_score"
    route_calculator = RouteCalculator(
        G=bike_network_nx, config=config, weight_option=weight_option
    )
    route_calculator.calculate_routes_for_all_weights(final_gdf, [weight_option])

    return 0


def serve(args: argparse.Namespace) -> int:
    """Start the GraphHopper-backed FastAPI routing server."""
    import logging

    import uvicorn

    from safe_cycling.api import routing_server

    logging.basicConfig(
        level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s"
    )

    routing_server._default_country = args.country.lower().replace(",", "").replace(" ", "_")
    if routing_server._default_country != "germany":
        print("Only country='germany' is supported in the production backend.")
        return 1
    if args.graphhopper_url:
        os.environ["GRAPHHOPPER_BASE_URL"] = args.graphhopper_url
    routing_server._load_country_metadata()

    uvicorn.run(routing_server.app, host=args.host, port=args.port)
    return 0


def main() -> int:
    """Main CLI entry point."""
    parser = argparse.ArgumentParser(
        prog="safe-cycling",
        description="Cycling infrastructure safety analysis tool"
    )
    parser.add_argument(
        "--config", "-c",
        default="config/network.ini",
        help="Path to configuration file (default: config/network.ini)"
    )

    subparsers = parser.add_subparsers(dest="command", help="Available commands")

    # Analyze command
    analyze_parser = subparsers.add_parser("analyze", help="Run full analysis workflow")
    analyze_parser.add_argument(
        "--location", "-l",
        help="Override location from config (e.g., 'Hamburg, Germany')"
    )
    analyze_parser.add_argument(
        "--recalculate-adjustments",
        action="store_true",
        help="Force recalculation of the score adjustment models"
    )
    analyze_parser.add_argument(
        "--unsplit",
        action="store_true",
        help=(
            "Keep OSM network edges unsplit and compute length-weighted "
            "crossing scores (GraphHopper-style)"
        ),
    )
    analyze_parser.add_argument(
        "--split-crossings",
        action="store_true",
        help="Split edges at crossing buffers via geometric overlay",
    )

    # Production-friendly name for the same configurable network-building workflow.
    build_parser = subparsers.add_parser(
        "build-network", help="Create and adjust a scored cycling network"
    )
    build_parser.add_argument(
        "--location",
        "-l",
        help="Override location from config (e.g., 'Hamburg, Germany')",
    )
    build_parser.add_argument(
        "--recalculate-adjustments",
        action="store_true",
        help="Force recalculation of the score adjustment models",
    )
    build_parser.add_argument(
        "--unsplit",
        action="store_true",
        help=(
            "Keep OSM network edges unsplit and compute length-weighted "
            "crossing scores (GraphHopper-style)"
        ),
    )
    build_parser.add_argument(
        "--split-crossings",
        action="store_true",
        help="Split edges at crossing buffers via geometric overlay"
    )

    # Route command
    route_parser = subparsers.add_parser("route", help="Calculate a route")
    route_parser.add_argument(
        "--location", "-l",
        help="Override location from config (must match a network built with 'analyze')"
    )
    route_parser.add_argument(
        "--start", "-s",
        help="Start position as 'lat,lon' (e.g., '50.725,7.091')"
    )
    route_parser.add_argument(
        "--end", "-e",
        help="End position as 'lat,lon' (e.g., '50.726,7.126')"
    )
    route_parser.add_argument(
        "--weight", "-w",
        choices=["adjusted_score", "length", "adjusted_score_length"],
        help="Weight option for routing (default: adjusted_score)"
    )

    # Serve command
    serve_parser = subparsers.add_parser(
        "serve", help="Start the GraphHopper-backed FastAPI routing server"
    )
    serve_parser.add_argument(
        "--country", default="germany", help="Default country scope"
    )
    serve_parser.add_argument(
        "--graphhopper-url",
        default=None,
        help="Base URL for the GraphHopper safe-cycling service",
    )
    serve_parser.add_argument(
        "--port", type=int, default=8000, help="Port to listen on"
    )
    serve_parser.add_argument(
        "--host", default="0.0.0.0", help="Host to bind to"
    )

    args = parser.parse_args()

    if args.command in {"analyze", "build-network"}:
        return analyze(args)
    elif args.command == "route":
        return route(args)
    elif args.command == "serve":
        return serve(args)
    else:
        parser.print_help()
        return 0


if __name__ == "__main__":
    sys.exit(main())
