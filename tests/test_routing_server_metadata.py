from fastapi.testclient import TestClient

from safe_cycling.api import routing_server


def setup_function():
    routing_server._countries.clear()
    routing_server._default_country = "germany"


def test_country_metadata_replaces_city_list(tmp_path, monkeypatch):
    boundary_path = _write_boundary(tmp_path)
    monkeypatch.setattr(routing_server, "_default_germany_boundary_path", boundary_path)

    countries = routing_server.list_countries()

    assert [country["country"] for country in countries] == ["germany"]
    assert countries[0]["centre"]["lat"] == 51.16336
    assert "bbox" in countries[0]


def test_city_endpoint_remains_germany_compatibility_alias(tmp_path, monkeypatch):
    boundary_path = _write_boundary(tmp_path)
    monkeypatch.setattr(routing_server, "_default_germany_boundary_path", boundary_path)

    response = TestClient(routing_server.app).get("/api/city", params={"city": "hamburg"}).json()

    assert response["country"] == "germany"
    assert response["city"] == "germany"
    assert response["boundary"] is not None


def _write_boundary(tmp_path):
    boundary_path = tmp_path / "germany.geojson"
    boundary_path.write_text(
        """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "type": "Feature",
              "properties": {},
              "geometry": {
                "type": "Polygon",
                "coordinates": [[[5.0, 47.0], [15.0, 47.0], [15.0, 55.0], [5.0, 55.0], [5.0, 47.0]]]
              }
            }
          ]
        }
        """,
        encoding="utf-8",
    )
    return boundary_path
