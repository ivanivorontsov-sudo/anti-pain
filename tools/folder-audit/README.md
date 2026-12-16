# Folder Audit v1.0.0

Offline command-line utility for creating and checking SHA-256 snapshots of directory trees. It detects added, changed, and missing regular files without deleting or modifying scanned content.

## Requirements

Python 3.10 or newer. Standard library only. No network access, account, telemetry, or third-party package is used.

## Usage

```sh
python folder_audit.py snapshot ./important-data ./important-data.snapshot.json
python folder_audit.py verify ./important-data ./important-data.snapshot.json
python folder_audit.py verify ./important-data ./important-data.snapshot.json --json
```

Exit codes: `0` verified/no differences, `1` differences found, `2` invalid input or I/O error. Store the manifest outside the scanned directory. Keep a copy of the manifest somewhere independent of the data being checked; a snapshot stored only beside the data cannot protect against loss of both.

Symlinks are skipped (including directory symlinks); only regular files are included. Empty directories are not represented. SHA-256 verifies file contents, not authenticity of the manifest: protect the manifest separately if tamper resistance is required. Verification reads every included file and may take time on large or slow drives.

## Tests

```sh
python -m unittest discover -s tests -v
```

Licensed under GNU Affero General Public License v3.0; see the repository root `LICENSE`.
