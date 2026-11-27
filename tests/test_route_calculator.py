import networkx as nx
import pytest
from shapely.geometry import MultiLineString

from safe_cycling.config import Config
from safe_cycling.routing.route_calculator import RouteCalculator


def make_config() -> Config:
    config = Config()
    config.routing.start_pos = (50.0, 7.0)
    config.routing.end_pos = (50.1, 7.1)
    return config


def make_graph() -> nx.MultiDiGraph:
    graph = nx.MultiDiGraph()
    graph.add_node(1, x=0.0, y=0.0)
    graph.add_node(2, x=1.0, y=0.0)
    return graph


def test_safety_prioritized_weight_is_length_aware_with_tie_breaker():
    graph = make_graph()
    graph.add_edge(1, 2, key=0, length=100.0, adjusted_score=0.4, push_lane=0)
    calculator = RouteCalculator(
        G=graph,
        config=make_config(),
        weight_option="adjusted_score",
    )

    calculator.prepare_graph()

    assert graph[1][2][0]["weight"] == pytest.approx(40.5)


def test_zero_score_edge_retains_positive_distance_cost():
    graph = make_graph()
    graph.add_edge(1, 2, key=0, length=100.0, adjusted_score=0.0, push_lane=0)
    calculator = RouteCalculator(
        G=graph,
        config=make_config(),
        weight_option="adjusted_score",
    )

    calculator.prepare_graph()

    assert graph[1][2][0]["weight"] == pytest.approx(0.5)


def test_route_statistics_use_the_parallel_edge_selected_by_dijkstra():
    graph = make_graph()
    graph.add_edge(1, 2, key=0, length=100.0, adjusted_score=0.8, push_lane=0)
    graph.add_edge(1, 2, key=1, length=120.0, adjusted_score=0.1, push_lane=0)
    calculator = RouteCalculator(
        G=graph,
        config=make_config(),
        weight_option="adjusted_score",
    )
    calculator.prepare_graph()

    route = [1, 2]
    stats = calculator.get_route_statistics(route)

    assert stats is not None
    assert stats["total_length_m"] == pytest.approx(120.0)
    assert stats["length_weighted_mean_score"] == pytest.approx(0.1)


def test_balanced_and_shortest_formulas_are_unchanged():
    graph = make_graph()
    graph.add_edge(1, 2, key=0, length=100.0, adjusted_score=0.4, push_lane=0)

    shortest = RouteCalculator(G=graph, config=make_config(), weight_option="length")
    shortest.prepare_graph()
    assert graph[1][2][0]["weight"] == pytest.approx(100.0)

    balanced = RouteCalculator(
        G=graph,
        config=make_config(),
        weight_option="adjusted_score_length",
    )
    balanced.prepare_graph()
    assert graph[1][2][0]["weight"] == pytest.approx(140.0)


def test_route_geometry_flattens_multiline_edges():
    graph = make_graph()
    graph.add_edge(
        1,
        2,
        key=0,
        length=2.0,
        adjusted_score=0.2,
        push_lane=0,
        geometry=MultiLineString(
            [
                [(0.0, 0.0), (1.0, 0.0)],
                [(1.0, 0.0), (2.0, 0.0)],
            ]
        ),
    )
    calculator = RouteCalculator(G=graph, config=make_config())
    calculator.prepare_graph()

    route_geometry = calculator.get_route_geometry([1, 2])

    assert route_geometry is not None
    assert route_geometry.geom_type == "LineString"
    assert route_geometry.length == pytest.approx(2.0)


def make_projected_line_graph(push_edges, ride_edges) -> nx.MultiDiGraph:
    """Nodes 1..5 on a projected x axis, 1 at x=0 and each next node 100 m further."""
    graph = nx.MultiDiGraph(crs="EPSG:25832")
    for node in range(1, 6):
        graph.add_node(node, x=(node - 1) * 100.0, y=0.0)
    for u, v in push_edges:
        graph.add_edge(u, v, key=0, length=100.0, adjusted_score=0.0, push_lane=1)
    for u, v in ride_edges:
        graph.add_edge(u, v, key=0, length=100.0, adjusted_score=0.2, push_lane=0)
    return graph


def route_between(graph, start_xy, end_xy, weight_option="adjusted_score"):
    calculator = RouteCalculator(G=graph, config=make_config(), weight_option=weight_option)
    # Test coordinates are already in the projected CRS.
    calculator.transform_point = lambda lon, lat: (lon, lat)
    calculator.start_lon, calculator.start_lat = start_xy
    calculator.end_lon, calculator.end_lat = end_xy
    calculator.prepare_graph()
    return calculator.calculate_route()


@pytest.mark.parametrize("weight_option", ["length", "adjusted_score_length", "adjusted_score"])
def test_start_next_to_push_only_node_snaps_to_rideable_node(weight_option):
    # Node 1 (the address) only connects through a footway, like a building entrance.
    graph = make_projected_line_graph(
        push_edges=[(1, 2), (2, 1)],
        ride_edges=[(2, 3), (3, 2), (3, 4), (4, 3)],
    )

    route = route_between(graph, (0.0, 0.0), (300.0, 0.0), weight_option)

    assert route == [2, 3, 4]


def test_end_reached_only_by_push_lanes_snaps_to_rideable_node():
    # Node 5 (the destination) is only reachable via steps/footway from node 4.
    graph = make_projected_line_graph(
        push_edges=[(4, 5), (5, 4)],
        ride_edges=[(1, 2), (2, 3), (3, 4)],
    )

    route = route_between(graph, (0.0, 0.0), (400.0, 0.0))

    assert route == [1, 2, 3, 4]


def test_push_lane_as_only_connection_returns_no_route():
    # Two rideable parts joined only by a push lane: the router must not ride it.
    graph = make_projected_line_graph(
        push_edges=[(2, 3)],
        ride_edges=[(1, 2), (3, 4)],
    )

    assert route_between(graph, (0.0, 0.0), (300.0, 0.0)) is None


def test_rideable_detour_is_used_instead_of_push_lane():
    graph = make_projected_line_graph(
        push_edges=[(2, 3)],
        ride_edges=[(1, 2), (3, 4), (2, 5), (5, 3)],
    )

    assert route_between(graph, (0.0, 0.0), (300.0, 0.0)) == [1, 2, 5, 3, 4]
