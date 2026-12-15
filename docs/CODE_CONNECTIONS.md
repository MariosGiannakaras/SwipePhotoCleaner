# Repository file, declaration and call-site inventory

The previously generated 199-path lexical inventory is historical and does not describe the current v0.1.20 source. Its original content is preserved in the [immutable pre-cleanup snapshot](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/67b11a9d3350c1cdb18887de894cd46fb8767f34/docs/CODE_CONNECTIONS.md).

The reproducible generator is [`tools/code_inventory.py`](../tools/code_inventory.py). When a fresh full tracked-file checkout is available and a call-site inventory is needed, regenerate with `python3 tools/code_inventory.py` from that checkout. Do not treat this pointer or the historical inventory as current compiler-resolved call graph evidence. No regeneration is claimed in D24-139 because the checkout is inaccessible from the current environment. Current production owner coverage and evidence are in [AUDIT.md](../AUDIT.md).
