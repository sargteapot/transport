# FW Driver route planner candidate

Driver-controlled sequence of load and unload actions from assigned New and WIP jobs.
Reuses FW Collections' nearest-stop heuristic, with load-before-unload constraint.
Manual order saved locally by company, fleet and driver; no Firestore schema, sync, signatures, package or signing changes.
Already loaded vehicles only have unload actions; completed jobs disappear, new jobs are appended/reconciled.
Explicit starting address and geocoding consent; per-stop Google Maps handoff with consent. No GPS permission added.
Not truck-aware navigation or deck/capacity optimisation. Validate truck access and loading configuration independently.
Before release: verify debug build/test, test real phone loading/reordering and job changes, account switching, offline manual ordering, address failures and map handoff.
Production release/version remain unchanged until verified.
