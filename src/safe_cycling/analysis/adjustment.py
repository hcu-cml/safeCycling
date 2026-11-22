"""Pooled lane-aware OLS adjustment for perceived cycling-unsafety scores."""

from __future__ import annotations

import hashlib
import os
import warnings
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import geopandas as gpd
import joblib
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd
import sklearn
from sklearn.exceptions import InconsistentVersionWarning
from sklearn.linear_model import LinearRegression
from sklearn.metrics import mean_squared_error, r2_score

from safe_cycling.config import Config, load_config

MODEL_SPEC = "pooled_lane_ols"
MODEL_SCHEMA_VERSION = 2
CORE_FEATURES = (
    "maxspeed_score",
    "lane_score_normalized",
    "has_parking",
    "is_crossing",
)


@dataclass
class LaneLinearEquation:
    """A deployable lane-specific equation derived from the pooled OLS fit."""

    feature_names: Tuple[str, ...]
    intercept: float
    coefficients: np.ndarray

    @property
    def coef_(self) -> np.ndarray:
        return self.coefficients

    @property
    def intercept_(self) -> float:
        return self.intercept

    def predict(self, values: pd.DataFrame | np.ndarray) -> np.ndarray:
        frame = pd.DataFrame(values, columns=self.feature_names)
        matrix = frame.loc[:, self.feature_names].to_numpy(dtype=float)
        return self.intercept + matrix @ self.coefficients


class Adjustment:
    """Fit and apply one pooled OLS with lane-by-indicator interactions."""

    def __init__(
        self,
        config: Optional[Config] = None,
        config_file: str = "config/network.ini",
    ):
        """
        Initialize the Adjustment instance.

        Parameters:
            config: Pre-loaded Config object. If None, loads from config_file.
            config_file: Path to configuration file (used if config is None).
        """
        self.config = config if config is not None else load_config(config_file)

        # Extract adjustment configuration
        self.training_data_file = self.config.adjustment.training_data_file
        self.bike_path_types = self.config.adjustment.bike_path_types
        self.adjusted_score_settings = self.config.adjustment.adjusted_score_settings
        self.print_metrics = self.config.adjustment.print_metrics
        self.model_spec = self.config.adjustment.model_spec
        self.recalculate_model = self.config.adjustment.recalculate_model

        # Load training data
        self.df = pd.read_csv(self.training_data_file)
        self.models: Dict[str, LaneLinearEquation] = {}
        self.pooled_model: Optional[LinearRegression] = None
        self.model_artifact: Optional[Dict[str, Any]] = None
        self.core_cols = list(CORE_FEATURES)
        self.reference_lane = self.bike_path_types[0]

        # Placeholders for preprocessed data
        self.X: Optional[pd.DataFrame] = None
        self.Y: Optional[pd.Series] = None

    def preprocess_data(self) -> None:
        """Build the reference-coded pooled design used by the primary model."""
        self.X = self.build_pooled_design(self.df)
        self.Y = self.df['Score']

    def build_pooled_design(self, data: pd.DataFrame) -> pd.DataFrame:
        """Return core indicators, lane dummies, and lane-by-indicator terms."""
        required = ["BikePathType", *self.core_cols]
        missing = [column for column in required if column not in data.columns]
        if missing:
            raise ValueError(f"Missing pooled-model columns: {missing}")

        core = data[self.core_cols].astype(float).reset_index(drop=True)
        design = core.copy()
        for lane_type in self.bike_path_types[1:]:
            dummy_name = f"lane[{lane_type}]"
            dummy = (data["BikePathType"].reset_index(drop=True) == lane_type).astype(float)
            design[dummy_name] = dummy
        for lane_type in self.bike_path_types[1:]:
            dummy = design[f"lane[{lane_type}]"]
            for feature in self.core_cols:
                design[f"lane[{lane_type}]:{feature}"] = core[feature] * dummy
        return design

    def _training_hash(self) -> str:
        return hashlib.sha256(Path(self.training_data_file).read_bytes()).hexdigest()

    def _cache_path(self) -> Path:
        return Path(__file__).with_name("adjustment_models.pkl")

    def _artifact_is_current(self, artifact: Any) -> bool:
        return (
            isinstance(artifact, dict)
            and artifact.get("schema_version") == MODEL_SCHEMA_VERSION
            and artifact.get("model_spec") == self.model_spec
            and artifact.get("training_sha256") == self._training_hash()
            # A pickle from another scikit-learn version is refitted (instant on 100 rows)
            # instead of being unpickled across versions.
            and artifact.get("sklearn_version") == sklearn.__version__
            and artifact.get("core_features") == self.core_cols
            and artifact.get("lane_order") == self.bike_path_types
            and isinstance(artifact.get("pooled_model"), LinearRegression)
            and set(artifact.get("lane_models", {})) == set(self.bike_path_types)
        )

    def _activate_artifact(self, artifact: Dict[str, Any]) -> None:
        self.model_artifact = artifact
        self.pooled_model = artifact["pooled_model"]
        self.models = artifact["lane_models"]
        self.preprocess_data()

    def _derive_lane_equations(
        self, pooled_model: LinearRegression, design_columns: List[str]
    ) -> Dict[str, LaneLinearEquation]:
        coefficients = dict(zip(design_columns, pooled_model.coef_, strict=True))
        equations: Dict[str, LaneLinearEquation] = {}
        for lane_type in self.bike_path_types:
            intercept = float(pooled_model.intercept_)
            slopes = np.array([coefficients[name] for name in self.core_cols], dtype=float)
            if lane_type != self.reference_lane:
                intercept += float(coefficients[f"lane[{lane_type}]"])
                slopes += np.array(
                    [coefficients[f"lane[{lane_type}]:{name}"] for name in self.core_cols],
                    dtype=float,
                )
            equations[lane_type] = LaneLinearEquation(
                feature_names=tuple(self.core_cols),
                intercept=intercept,
                coefficients=slopes,
            )
        return equations

    def fit(self) -> None:
        """Fit the pooled lane-by-indicator OLS or load an exact matching cache."""
        if self.model_spec != MODEL_SPEC:
            raise ValueError(f"Unsupported adjustment model_spec: {self.model_spec!r}")
        if len(self.df) != 100:
            raise ValueError(f"Expected 100 corrected training scenes, found {len(self.df)}")
        unknown_lanes = sorted(set(self.df["BikePathType"]) - set(self.bike_path_types))
        if unknown_lanes:
            raise ValueError(f"Unexpected BikePathType values: {unknown_lanes}")

        model_file = self._cache_path()
        if not self.recalculate_model and model_file.exists():
            if self.print_metrics:
                print(f"Loading cached models from {model_file}...")
            try:
                with warnings.catch_warnings():
                    # Version mismatches are detected in _artifact_is_current and refitted.
                    warnings.simplefilter("ignore", InconsistentVersionWarning)
                    artifact = joblib.load(model_file)
                if self._artifact_is_current(artifact):
                    self._activate_artifact(artifact)
                    return
                if self.print_metrics:
                    print(
                        "Cached model does not match the training data or the installed "
                        "scikit-learn version; retraining."
                    )
            except Exception as e:
                print(f"Warning: Failed to load {model_file} ({e}). Retraining...")

        if self.print_metrics:
            print("Training adjustment models...")

        self.preprocess_data()
        assert self.X is not None and self.Y is not None
        pooled_model = LinearRegression()
        pooled_model.fit(self.X, self.Y)
        lane_models = self._derive_lane_equations(pooled_model, self.X.columns.tolist())
        data_path = Path(self.training_data_file)
        try:
            stored_path = data_path.resolve().relative_to(Path.cwd().resolve()).as_posix()
        except ValueError:
            stored_path = data_path.as_posix()

        artifact = {
            "schema_version": MODEL_SCHEMA_VERSION,
            "model_spec": MODEL_SPEC,
            "training_data_file": stored_path,
            "training_sha256": self._training_hash(),
            "sklearn_version": sklearn.__version__,
            "core_features": self.core_cols,
            "lane_order": self.bike_path_types,
            "reference_lane": self.reference_lane,
            "design_columns": self.X.columns.tolist(),
            "pooled_model": pooled_model,
            "lane_models": lane_models,
        }
        self._activate_artifact(artifact)

        try:
            joblib.dump(artifact, model_file)
            if self.print_metrics:
                print(f"Pooled OLS artifact cached successfully to {model_file}")
        except Exception as e:
            print(f"Warning: Failed to save models to {model_file} ({e})")

    def predict(self, bike_path_type: str, X: pd.DataFrame) -> np.ndarray:
        """
        Predict scores for the given bike path type.

        Parameters:
            bike_path_type: The type of bike path.
            X: Feature matrix with core columns.

        Returns:
            Clipped predictions in range [0, 1].
        """
        model = self.models.get(bike_path_type)
        if model is None:
            raise ValueError(f"No model found for BikePathType: {bike_path_type}")

        X = pd.DataFrame(X, columns=self.core_cols)[self.core_cols]
        predictions = model.predict(X)

        num_out_of_bounds = int(np.sum((predictions < 0) | (predictions > 1)))
        total_predictions = len(predictions)
        if self.print_metrics:
            print(f"Out-of-bound predictions for {bike_path_type}: {num_out_of_bounds} "
                  f"out of {total_predictions} "
                  f"({(num_out_of_bounds / total_predictions) * 100:.2f}%)")

        return np.clip(predictions, 0, 1)

    def check_multicollinearity(self) -> pd.DataFrame:
        """Check for multicollinearity among the predictor variables."""
        self.preprocess_data()
        X = self.X[self.core_cols] if self.X is not None else self.df[self.core_cols]
        corr_matrix = X.corr(method='pearson')
        print(f"Correlation matrix:\n{corr_matrix}\n")
        return corr_matrix

    def print_coefficients(self) -> None:
        """Print the coefficients of the trained models."""
        for bike_path_type, model in self.models.items():
            print(f"Coefficients for {bike_path_type}:")
            names, coefs = self._get_model_feature_names_and_coefs(model)
            if coefs is None:
                print("(No coefficients found)\n")
                continue
            for name, coef in zip(names, coefs):
                print(f"{name}: {coef}")
            print("\n")

    def _get_model_feature_names_and_coefs(
        self, model: LaneLinearEquation
    ) -> Tuple[np.ndarray, Optional[np.ndarray]]:
        """Return feature names and coefficients for a derived lane equation."""
        return np.array(model.feature_names), model.coef_

    def evaluate(self, bike_path_type: str) -> Dict[str, float]:
        """Evaluate model performance for a specific bike path type."""
        model = self.models.get(bike_path_type)
        if model is None:
            raise ValueError(f"No model found for BikePathType: {bike_path_type}")

        mask = self.df['BikePathType'] == bike_path_type
        X = self.df.loc[mask, self.core_cols]
        y = self.df.loc[mask, 'Score']

        y_pred = self.predict(bike_path_type, X)

        return {'MSE': mean_squared_error(y, y_pred), 'R2': r2_score(y, y_pred)}

    def _ensure_dir(self, output_dir: str) -> str:
        """Ensure the output directory exists."""
        if not output_dir or str(output_dir).strip() == "":
            output_dir = "plots"
        os.makedirs(output_dir, exist_ok=True)
        return output_dir

    def plot_feature_correlation(self, output_dir: str = "plots") -> None:
        """Save a Pearson correlation heatmap (features only) to a PDF."""
        self.preprocess_data()
        output_dir = self._ensure_dir(output_dir)

        corr = self.df[self.core_cols].corr(method='pearson')

        plt.figure()
        im = plt.imshow(corr.values, interpolation="nearest")
        plt.title("Feature Correlation (Pearson)")
        plt.xticks(range(len(self.core_cols)), self.core_cols, rotation=45, ha="right")
        plt.yticks(range(len(self.core_cols)), self.core_cols)
        plt.colorbar(im, fraction=0.046, pad=0.04)
        plt.tight_layout()
        plt.savefig(
            os.path.join(output_dir, "feature_correlation.pdf"),
            format="pdf",
            bbox_inches="tight",
        )
        plt.close()

    def plot_score_distribution_by_type(self, output_dir: str = "plots") -> None:
        """Save a boxplot of the target Score per BikePathType to a PDF."""
        output_dir = self._ensure_dir(output_dir)
        types = sorted(self.df["BikePathType"].dropna().unique().tolist())
        grouped = [
            self.df.loc[self.df["BikePathType"] == t, "Score"].dropna().values
            for t in types
        ]

        plt.figure()
        plt.boxplot(grouped, labels=types, showfliers=True)
        plt.ylabel("Score")
        plt.title("Score Distribution by BikePathType")
        plt.xticks(rotation=20, ha="right")
        plt.tight_layout()
        plt.savefig(
            os.path.join(output_dir, "score_distribution_by_type.pdf"),
            format="pdf",
            bbox_inches="tight",
        )
        plt.close()

    def plot_coefficients_per_type(self, output_dir: str = "plots") -> None:
        """For each bike path type model, save a bar chart of linear core feature coefficients."""
        if not self.models:
            self.fit()
        output_dir = self._ensure_dir(output_dir)

        for t, model in self.models.items():
            names, coefs = self._get_model_feature_names_and_coefs(model)
            if coefs is None:
                continue
            coef_map = {k: 0.0 for k in self.core_cols}
            for name, coef in zip(names, coefs):
                base = name.split("__")[-1]
                if base in self.core_cols:
                    coef_map[base] = coef
            plt.figure()
            plt.bar(list(coef_map.keys()), list(coef_map.values()))
            plt.title(f"Coefficients — {t}")
            plt.ylabel("Coefficient")
            plt.xticks(rotation=45, ha="right")
            plt.tight_layout()
            plt.savefig(
                os.path.join(output_dir, f"coefficients_{t}.pdf"),
                format="pdf",
                bbox_inches="tight",
            )
            plt.close()

    def plot_coefficients_heatmap(self, output_dir: str = "plots") -> None:
        """Save a heatmap of regression coefficients (rows = Lane type, columns = features)."""
        if not self.models:
            self.fit()
        output_dir = self._ensure_dir(output_dir)

        feature_label_map = {
            "maxspeed_score": "Speed limit",
            "lane_score_normalized": "Number of lanes",
            "has_parking": "On-street parking",
            "is_crossing": "Street intersection",
        }
        feature_labels = [feature_label_map[c] for c in self.core_cols]

        type_label_map = {
            "cycle_lane": "Cycle",
            "safety_lane": "Safety",
            "separated_lane": "Separated",
            "shared_lane": "Shared",
        }
        types = list(self.bike_path_types)
        type_labels = [type_label_map.get(t, t) for t in types]

        data = np.full((len(types), len(self.core_cols)), np.nan, dtype=float)
        for i, t in enumerate(types):
            model = self.models.get(t)
            if model is None:
                continue
            names, coefs = self._get_model_feature_names_and_coefs(model)
            if coefs is None:
                continue
            row_vals = []
            for c in self.core_cols:
                val = np.nan
                for name, coef in zip(names, coefs):
                    base = name.split("__")[-1]
                    if base == c:
                        val = coef
                        break
                row_vals.append(val)
            data[i, :] = row_vals

        finite_vals = data[np.isfinite(data)]
        if finite_vals.size == 0:
            return
        vmin, vmax = float(np.min(finite_vals)), float(np.max(finite_vals))
        if vmin == vmax:
            vmin -= 1e-6
            vmax += 1e-6
        thresh = (vmin + vmax) / 2.0

        plt.figure()
        im = plt.imshow(
            data,
            aspect="auto",
            interpolation="nearest",
            cmap="coolwarm",
            vmin=vmin,
            vmax=vmax,
        )
        plt.ylabel("Lane type")
        plt.xlabel("Indicators")
        plt.yticks(ticks=range(len(types)), labels=type_labels)
        plt.xticks(
            ticks=range(len(self.core_cols)),
            labels=feature_labels,
            rotation=45,
            ha="right",
        )
        cbar = plt.colorbar(im, fraction=0.046, pad=0.04)
        cbar.set_label("Coefficient", rotation=90)

        for i in range(len(types)):
            for j in range(len(self.core_cols)):
                val = data[i, j]
                if np.isfinite(val):
                    txt_color = "white" if val > thresh else "black"
                    plt.text(
                        j,
                        i,
                        f"{val:.3f}",
                        ha="center",
                        va="center",
                        fontsize=9,
                        color=txt_color,
                    )

        plt.tight_layout()
        plt.savefig(
            os.path.join(output_dir, "coefficients_heatmap.pdf"),
            format="pdf",
            bbox_inches="tight",
        )
        plt.close()

    def plot_predicted_vs_actual_all_types(
        self,
        output_dir: str = "plots",
        filename: str = "predicted_vs_actual_all_types.pdf"
    ) -> str:
        """Create a scatter plot of predicted vs actual for all BikePathType values."""
        if not self.models:
            self.fit()
        output_dir = self._ensure_dir(output_dir)

        markers = ['o', 's', '^', 'D', 'v', 'P', 'X', '*']
        plt.figure()
        any_points = False

        for idx, t in enumerate(self.bike_path_types):
            mask = self.df['BikePathType'] == t
            df_t = self.df.loc[mask, :].copy()
            if df_t.empty or t not in self.models:
                continue

            X_t = df_t[self.core_cols].copy()
            y_true = df_t['Score'].values
            y_pred = np.clip(self.models[t].predict(X_t), 0, 1)

            m = markers[idx % len(markers)]
            plt.scatter(y_true, y_pred, marker=m, alpha=0.6, label=t)
            any_points = True

        plt.plot([0, 1], [0, 1])
        plt.xlabel("Actual Score")
        plt.ylabel("Predicted Score")
        plt.xlim(0, 1)
        plt.ylim(0, 1)
        if any_points:
            plt.legend(title="Lane type")
        plt.tight_layout()
        out_path = os.path.join(output_dir, filename)
        plt.savefig(out_path, format="pdf", bbox_inches="tight")
        plt.close()
        return out_path

    def plot_predicted_vs_actual_per_type(self, output_dir: str = "plots") -> None:
        """For each bike path type, save a scatter of predicted vs actual."""
        if not self.models:
            self.fit()
        output_dir = self._ensure_dir(output_dir)

        for t in self.bike_path_types:
            mask = self.df['BikePathType'] == t
            df_t = self.df.loc[mask, :].copy()
            if df_t.empty or t not in self.models:
                continue

            X_t = df_t[self.core_cols].copy()
            y_true = df_t['Score'].values
            y_pred = np.clip(self.models[t].predict(X_t), 0, 1)

            plt.figure()
            plt.scatter(y_true, y_pred)
            plt.plot([0, 1], [0, 1])
            plt.xlabel("Actual Score")
            plt.ylabel("Predicted Score")
            plt.xlim(0, 1)
            plt.ylim(0, 1)
            plt.tight_layout()
            plt.savefig(
                os.path.join(output_dir, f"predicted_vs_actual_{t}.pdf"),
                format="pdf",
                bbox_inches="tight",
            )
            plt.close()

    def export_all_plots(self, output_dir: str = "plots") -> List[str]:
        """Generate all standard diagnostics as PDFs."""
        output_dir = self._ensure_dir(output_dir)
        if not self.models:
            self.fit()
        self.preprocess_data()

        written = []
        self.plot_feature_correlation(output_dir)
        written.append(os.path.join(output_dir, "feature_correlation.pdf"))

        self.plot_score_distribution_by_type(output_dir)
        written.append(os.path.join(output_dir, "score_distribution_by_type.pdf"))

        self.plot_coefficients_heatmap(output_dir)
        written.append(os.path.join(output_dir, "coefficients_heatmap.pdf"))

        combined_path = self.plot_predicted_vs_actual_all_types(output_dir)
        written.append(combined_path)

        self.plot_coefficients_per_type(output_dir)
        self.plot_predicted_vs_actual_per_type(output_dir)

        for t in self.bike_path_types:
            written.append(os.path.join(output_dir, f"coefficients_{t}.pdf"))
            written.append(os.path.join(output_dir, f"predicted_vs_actual_{t}.pdf"))

        return written

    def adjust_scores(
        self,
        scored_edges_gdf: gpd.GeoDataFrame,
        generate_plots: bool = False,
        output_dir: str = "plots"
    ) -> gpd.GeoDataFrame:
        """
        Perform the entire adjustment process on the scored edges GeoDataFrame.

        Parameters:
            scored_edges_gdf: The scored edges GeoDataFrame.
            generate_plots: Whether to generate diagnostic plots as PDFs.
            output_dir: Directory to save plots.

        Returns:
            GeoDataFrame with adjusted scores.
        """
        self.fit()
        if self.print_metrics:
            print("Adjustment models trained successfully!")
            self.check_multicollinearity()
            self.print_coefficients()
            for bpt in self.bike_path_types:
                metrics = self.evaluate(bpt)
                print(f"Evaluation metrics for {bpt}: {metrics}")

        if generate_plots:
            self.export_all_plots(output_dir=output_dir)

        X_pred = scored_edges_gdf[self.core_cols]
        scored_edges_gdf = scored_edges_gdf.copy()

        X_base = X_pred.copy()
        X_base["is_crossing"] = 0.0
        X_crossing = X_pred.copy()
        X_crossing["is_crossing"] = 1.0

        scored_edges_gdf["adjusted_score_base"] = 1.0
        scored_edges_gdf["adjusted_score_crossing"] = 1.0

        for bpt in self.bike_path_types:
            indices = scored_edges_gdf[bpt] == 1
            if indices.any():
                scored_edges_gdf.loc[indices, "adjusted_score_base"] = self.predict(
                    bpt, X_base.loc[indices]
                )
                scored_edges_gdf.loc[indices, "adjusted_score_crossing"] = self.predict(
                    bpt, X_crossing.loc[indices]
                )

        for lane_type, score in self.adjusted_score_settings.items():
            if lane_type in scored_edges_gdf.columns:
                mask = scored_edges_gdf[lane_type] == 1
                scored_edges_gdf.loc[mask, "adjusted_score_base"] = score
                scored_edges_gdf.loc[mask, "adjusted_score_crossing"] = score
            elif self.print_metrics:
                print(f"Warning: Lane type '{lane_type}' not found in the DataFrame columns.")

        if "crossing_ratio" in scored_edges_gdf.columns:
            crossing_ratio = (
                pd.to_numeric(scored_edges_gdf["crossing_ratio"], errors="coerce")
                .fillna(0.0)
                .clip(0.0, 1.0)
            )
        else:
            crossing_ratio = (
                pd.to_numeric(scored_edges_gdf["is_crossing"], errors="coerce")
                .fillna(0.0)
                .clip(0.0, 1.0)
            )

        has_crossing = crossing_ratio > 0.0
        scored_edges_gdf.loc[~has_crossing, "adjusted_score_crossing"] = (
            scored_edges_gdf.loc[~has_crossing, "adjusted_score_base"]
        )
        scored_edges_gdf["crossing_score_delta"] = (
            scored_edges_gdf["adjusted_score_crossing"]
            - scored_edges_gdf["adjusted_score_base"]
        )
        scored_edges_gdf["adjusted_score"] = np.clip(
            scored_edges_gdf["adjusted_score_base"]
            + crossing_ratio * scored_edges_gdf["crossing_score_delta"],
            0.0,
            1.0,
        )

        return scored_edges_gdf
