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
    "history": [
        # Fields are a superset of what the gateway and the wrapper ask sacct for.
        {"JobID": "48100", "JobIDRaw": "48100", "User": "ravi", "Account": "chem", "Partition": "compute",
         "State": "COMPLETED", "ExitCode": "0:0", "DerivedExitCode": "0:0",
         "Submit": "2026-12-17T09:00:00", "Start": "2026-12-17T09:00:05", "End": "2026-12-17T10:30:05",
         "Elapsed": "01:30:00", "Timelimit": "04:00:00", "NNodes": "2", "AllocCPUS": "16", "ReqMem": "8G",
         "MaxRSS": "", "TotalCPU": "23:10:00", "CPUTime": "24:00:00", "NodeList": "node[01-02]",
         "WorkDir": "{WORK}/home/ravi/md", "Reason": "None", "StdOut": "", "StdErr": "",
         "JobName": "md|equil"},
        {"JobID": "48100.batch", "JobIDRaw": "48100.batch", "User": "", "Account": "chem", "Partition": "",
         "State": "COMPLETED", "ExitCode": "0:0", "DerivedExitCode": "", "Submit": "2026-12-17T09:00:05",
         "Start": "2026-12-17T09:00:05", "End": "2026-12-17T10:30:05", "Elapsed": "01:30:00", "Timelimit": "",
         "NNodes": "1", "AllocCPUS": "8", "ReqMem": "", "MaxRSS": "1834524K", "TotalCPU": "00:01:00",
         "CPUTime": "12:00:00", "NodeList": "node01", "WorkDir": "", "Reason": "", "StdOut": "", "StdErr": "",
         "JobName": "batch"},
        {"JobID": "48100.0", "JobIDRaw": "48100.0", "User": "", "Account": "chem", "Partition": "",
         "State": "COMPLETED", "ExitCode": "0:0", "DerivedExitCode": "", "Submit": "2026-12-17T09:00:06",
         "Start": "2026-12-17T09:00:06", "End": "2026-12-17T10:30:00", "Elapsed": "01:29:54", "Timelimit": "",
         "NNodes": "2", "AllocCPUS": "16", "ReqMem": "", "MaxRSS": "2.5G", "TotalCPU": "23:09:00",
         "CPUTime": "23:58:24", "NodeList": "node[01-02]", "WorkDir": "", "Reason": "", "StdOut": "",
         "StdErr": "", "JobName": "pmemd.MPI"},
        {"JobID": "48150", "JobIDRaw": "48150", "User": "ananya", "Account": "mech", "Partition": "compute",
         "State": "FAILED", "ExitCode": "1:0", "DerivedExitCode": "1:0",
         "Submit": "2026-12-17T12:00:00", "Start": "2026-12-17T12:00:01", "End": "2026-12-17T12:03:01",
         "Elapsed": "00:03:00", "Timelimit": "01:00:00", "NNodes": "1", "AllocCPUS": "8", "ReqMem": "4G",
         "MaxRSS": "", "TotalCPU": "00:20:00", "CPUTime": "00:24:00", "NodeList": "node03",
         "WorkDir": "{WORK}/home/ananya", "Reason": "None", "StdOut": "/projects/ananya/cfd-%j.log",
         "StdErr": "/projects/ananya/cfd-%j.err", "JobName": "cfd-sweep"},
        {"JobID": "48160_2", "JobIDRaw": "48163", "User": "ravi", "Account": "chem", "Partition": "compute",
         "State": "CANCELLED by 1001", "ExitCode": "0:15", "DerivedExitCode": "0:0",
         "Submit": "2026-12-17T13:00:00", "Start": "2026-12-17T13:00:02", "End": "2026-12-17T13:10:00",
         "Elapsed": "00:09:58", "Timelimit": "01:00:00", "NNodes": "1", "AllocCPUS": "4", "ReqMem": "2G",
         "MaxRSS": "", "TotalCPU": "00:30:00", "CPUTime": "00:39:52", "NodeList": "node04",
         "WorkDir": "{WORK}/home/ravi/scan", "Reason": "None", "StdOut": "%x-%A_%3a.out", "StdErr": "",
         "JobName": "scan"},
        {"JobID": "48170", "JobIDRaw": "48170", "User": "root", "Account": "root", "Partition": "compute",
         "State": "COMPLETED", "ExitCode": "0:0", "DerivedExitCode": "0:0",
         "Submit": "2026-12-17T14:00:00", "Start": "2026-12-17T14:00:00", "End": "2026-12-17T14:00:10",
         "Elapsed": "00:00:10", "Timelimit": "00:10:00", "NNodes": "1", "AllocCPUS": "1", "ReqMem": "1G",
         "MaxRSS": "", "TotalCPU": "00:00:01", "CPUTime": "00:00:10", "NodeList": "node01",
         "WorkDir": "/root", "Reason": "None", "StdOut": "/etc/shadow", "StdErr": "", "JobName": "sneaky"},
        {"JobID": "48180", "JobIDRaw": "48180", "User": "ravi", "Account": "chem", "Partition": "compute",
         "State": "TIMEOUT", "ExitCode": "0:0", "DerivedExitCode": "0:0",
         "Submit": "2026-12-17T15:00:00", "Start": "2026-12-17T15:00:00", "End": "2026-12-17T16:00:00",
         "Elapsed": "01:00:00", "Timelimit": "01:00:00", "NNodes": "1", "AllocCPUS": "8", "ReqMem": "8G",
         "MaxRSS": "", "TotalCPU": "07:50:00", "CPUTime": "08:00:00", "NodeList": "node02",
         "WorkDir": "{WORK}/home/ravi", "Reason": "None", "StdOut": "/scratch/local/%j.out", "StdErr": "",
         "JobName": "long-run"},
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
