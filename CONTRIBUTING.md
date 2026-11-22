# Contributing

## Development setup

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -e ".[dev]"

npm --prefix frontend install
mvn -q -Dmaven.repo.local=.m2 -f graphhopper-safe-cycling/pom.xml package
```

## Checks

Run these from the repository root before opening a pull request:

```bash
ruff check src tests scripts
pytest
mvn -q -Dmaven.repo.local=.m2 -f graphhopper-safe-cycling/pom.xml test
npm --prefix frontend run build
```

`scripts/production/smoke_check.sh` needs GraphHopper and FastAPI running.

## Keeping Python and GraphHopper in sync

The score is implemented twice: in `src/safe_cycling/` (Python pipeline) and in
`graphhopper-safe-cycling/` (Java). If you change lane classification, indicators
or the model, change both and keep `tests/test_graphhopper_scoring.py` passing.
After refitting the model, regenerate
`config/graphhopper/safe_cycling_coefficients.json` with
`scripts/graphhopper/export_coefficients.py`.

## Code style

- Python: ruff and black settings in `pyproject.toml` (100-character lines).
- Java: Google Java Style.
- Frontend: Vite and React defaults.
