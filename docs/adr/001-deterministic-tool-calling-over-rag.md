# ADR-001: Deterministic Tool Calling + Structured Outputs Over Vector RAG

* **Status:** Accepted
* **Date:** 2026-11-30
* **Context:** Adaptive Training KMP MVP (`:server` + `:shared`)

## Context

When a user reports an acute injury or physical constraint (e.g., *"right elbow hurts after yesterday's session — remove elbow flexion load but keep shoulder stimulus"*), the application must modify an existing `WeeklyPlan` safely.

A common default in LLM prototypes is **Vector RAG** (embedding exercise descriptions into a vector database, retrieving top-$k$ chunks, and asking the LLM to rewrite the workout in free text or JSON). In a biomechanics and injury-management domain, pure vector similarity search introduces unacceptable failure modes:
1. **Semantic false positives:** An embedding query for *"shoulder exercise without elbow pain"* often retrieves exercises that mention `"elbow"` in their contraindication notes—surfacing the exact movements to avoid.
2. **Hallucinated exercises:** LLMs frequently invent plausible-sounding exercise names or IDs that do not exist in the application's catalog, breaking client rendering and progression tracking.
3. **Unnecessary operational complexity:** Managing an embedding pipeline and vector store adds infrastructure overhead without improving safety for a structured domain catalog of 30–500 curated movements.

## Decision

We will **not** use a vector database or RAG pipeline. Instead, we implement **Deterministic Tool Calling + Structured Outputs** using **JetBrains Koog 1.0** backed by **Google Gemini API**:

1. **Curated Domain Catalog:** Maintain a structured `exercise_catalog.json` where every exercise has explicit `movementPattern`, `jointStress`, and standardized `contraindications` tags.
2. **Deterministic Filtering Tools:** Expose typed Kotlin tools to Koog (`getCurrentPlan()` and `findSafeAlternatives(excludedContraindications, targetPattern)`). Safety filtering is executed in deterministic Kotlin code, never delegated to probabilistic vector similarity.
3. **Strict Structured Output + Validation Gate:** Require the model to return a `@Serializable PlanAdaptationDiff`. Before streaming the final diff to the client, `:server` runs the shared `PlanValidator` (`:shared` module). If any `exerciseId` is missing from the catalog or violates an excluded contraindication, `:server` triggers at most **1 bounded self-correction retry** with the exact validation error, falling back to a safe typed error if validation still fails.

## Consequences

### Positive
* **Zero hallucinated exercise IDs** reach the mobile client.
* **Biomechanical safety is testable and auditable:** Automated Prompt Evals can deterministically assert 0 contraindication violations across injury scenarios.
* **Lower latency & cost:** Eliminates embedding generation and vector DB round-trips.
* **Shared validation logic:** Because `:shared` exposes a `jvm()` target, the exact same `PlanValidator` protects both server outputs and client persistence.

### Trade-offs & Future Evolution
* **Catalog coverage dependency:** Adaptation quality depends on having safe alternatives tagged for each `(movementPattern, contraindication)` pair in `exercise_catalog.json`.
* **When to add hybrid retrieval later:** If the catalog scales past thousands of unstructured coaching notes or multi-week periodization articles, hybrid search (deterministic metadata pre-filtering + semantic retrieval) can be layered underneath `findSafeAlternatives` without changing the KMP client contract.