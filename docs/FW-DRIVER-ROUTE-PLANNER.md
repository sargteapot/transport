# FW Driver route planner candidate

Driver-controlled sequence of load and unload actions from assigned New and WIP jobs.
Reuses FW Collections' nearest-stop heuristic, with load-before-unload constraint.
Manual order saved locally by company, fleet and driver; no Firestore schema, sync, signatures, package or signing changes.
Already loaded vehicles only have unload actions; completed jobs disappear, new jobs are appended/reconciled.
Fresh foreground GPS fix by default using existing app location permissions; manually entered starting address is an optional fallback. No background location tracking or dispatch location writes. Explicit geocoding consent and per-stop Google Maps handoff.
Not truck-aware navigation or deck/capacity optimisation. Validate truck access and loading configuration independently.
Before release: verify debug build/test, test real phone loading/reordering and job changes, account switching, offline manual ordering, address failures and map handoff.
Production release/version remain unchanged until verified.

## GPS and multi-leg planning
The optional keep-unloading-order mode defaults on and inserts pending loads into the least additional straight-line distance position before their own delivery. The driver may reorder unloading stops before planning; disabling the option allows the original nearest-eligible-stop suggestion. Neither algorithm calculates truck-safe road routes, deck configuration or legal capacity. The user explicitly requested local-only route planning; no route sync to dispatch. Regression examples include Christchurch to Timaru pickup, Invercargill unload, then Queenstown. First manual planner debug CI passed; GPS candidate requires its own CI and device tests. Test precise/approximate permission, denied permission, location disabled, stale/no fix, manual fallback, and GPS request cancellation when leaving screen.
