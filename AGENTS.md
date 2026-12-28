# AGENTS.md

Orientation index for coding agents working in this repository.

## Project

D&D Roleplay Prep — web app for preparing and getting into character before D&D / TTRPG sessions.
Modular monolith backend (`backend/`, Spring Boot 4.1 + Spring Modulith 2.1 + jOOQ + Flyway + PostgreSQL 18/pgvector)
and static SPA frontend (`frontend/`, React 19 + Vite 8 + TanStack Router/Query + Orval).
Architecture brief and roadmap: `prompt0001.txt`. Setup and run instructions: `README.md`.

- Backend modules: `identity`, `campaign`, `character`, `prep`, `ai`, `shared` (Spring Modulith boundaries enforced by tests).
- Generated code is committed: `backend/src/generated/jooq`, `frontend/src/api/openapi.json`, `frontend/src/api/generated`.
- Stage 1 (foundation, auth, contracts) is done; stages 2–4 are tracked as issues.

## Agent skills

| Topic | Pointer |
| :--- | :--- |
| **Issue Tracker** | See `docs/agents/issue-tracker.md` (GitHub native sub-issues & blockers) |
| **Triage Labels** | See `docs/agents/triage-labels.md` (`ready-for-agent`, `needs-info`) |
| **Domain Docs** | See `docs/agents/domain.md` (`GLOSSARY.md`, `docs/adr/`) |
