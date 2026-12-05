"""Читает и атомарно записывает веса и метаданные моделей SPIN."""
import hashlib
import json
import logging
import os
from functools import lru_cache
from pathlib import Path
from tempfile import NamedTemporaryFile

import numpy as np

from v12_data import training_migration_path


LOGGER = logging.getLogger(__name__)
DEFAULT_MODEL_DIR = Path(__file__).resolve().with_name("models")
FORMAT_VERSION = 1


def model_directory():
    return Path(os.environ.get("RECOMMENDER_MODEL_DIR") or DEFAULT_MODEL_DIR)


@lru_cache(maxsize=2)
def model_signature(source_file):
    """При изменении модели или учебного SQL следующему запуску нужны новые веса."""
    source = Path(source_file)
    digest = hashlib.sha256(str(FORMAT_VERSION).encode("ascii"))
    for path in (source, source.with_name("synthetic_data.py"), training_migration_path()):
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def load_model(path, signature, restore):
    try:
        with path.open(encoding="utf-8") as file:
            data = json.load(file)
        if data["signature"] == signature:
            model = restore(data["model"])
            LOGGER.info("Loaded model from %s", path)
            return model
    except FileNotFoundError:
        pass
    except (OSError, ValueError, TypeError, KeyError, OverflowError, RecursionError) as error:
        LOGGER.warning("Cannot load model from %s: %s", path, error)
    return None


def save_model(path, signature, model):
    temporary = None
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        try:
            with NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as file:
                temporary = Path(file.name)
                json.dump({"signature": signature, "model": model}, file, ensure_ascii=False, allow_nan=False)
                file.flush()
                os.fsync(file.fileno())
            temporary.replace(path)
            LOGGER.info("Saved model to %s", path)
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)
    except (OSError, ValueError) as error:
        LOGGER.warning("Cannot save model to %s: %s", path, error)


def serialize_weights(network, shapes):
    return {name: np.asarray(getattr(network, name)).tolist() for name in shapes}


def restore_weights(network, weights, shapes):
    for name, shape in shapes.items():
        value = np.asarray(weights[name], dtype=float)
        if value.shape != shape or not np.isfinite(value).all():
            raise ValueError(f"Invalid weights: {name}")
        setattr(network, name, value if shape else float(value))
    return network
