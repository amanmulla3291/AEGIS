"""Shared state for the fake Slurm tools (a JSON file in $AEGIS_FAKE_STATE)."""
import json
import os

PATH = os.environ.get("AEGIS_FAKE_STATE", "/tmp/aegis-fake-state.json")

DEFAULT = {
    "nodes": {
        "node01": {"state": "allocated", "cpus": "32/0/0/32", "load": "31.80", "reason": "none"},
        "node02": {"state": "mixed", "cpus": "16/16/0/32", "load": "15.20", "reason": "none"},
        "node03": {"state": "drained", "cpus": "0/32/0/32", "load": "0.02",
                   "reason": "Kernel update pending"},
        "node04": {"state": "idle~", "cpus": "0/32/0/32", "load": "N/A", "reason": "none"},
    },
    "jobs": [
        ["48217", "ravi", "compute", "RUNNING", "2:14:31", "12:00:00", "1", "node01", "None", "md-solvate"],
        ["48218", "ananya", "compute", "RUNNING", "41:02", "4:00:00", "1", "node02", "None", "cfd|sweep"],
        ["48219_[1-4]", "ravi", "gpu", "PENDING", "0:00", "1:00:00", "1", "", "Resources", "bert-finetune"],
    ],
}


def load():
    if not os.path.exists(PATH):
        save(DEFAULT)
    with open(PATH) as fh:
        return json.load(fh)


def save(state):
    with open(PATH, "w") as fh:
        json.dump(state, fh)
