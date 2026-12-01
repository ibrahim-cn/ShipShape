# Ignore-file analysis fixtures

Both projects are synthetic. The Git policies are stored as `.gitignore.fixture` and `src/.gitignore.fixture` so they do not affect Git's treatment of the test resources. Upload them as `.gitignore` and `src/.gitignore`; keep the other paths unchanged. The local Compose build uses `Dockerfile.prod`, so `Dockerfile.prod.dockerignore` takes precedence over the context-root `.dockerignore`.

- **Risky:** Later rules reopen the synthetic dotenv file, generated output and local metadata remain included, and nested Git and selected Docker policies exclude a required source. The fallback Docker policy does not protect this build.
- **Corrected:** The selected policies protect sensitive paths and common artifacts, preserve a public example, and keep the literal Docker `COPY` inputs available. The nested source scope has no dependency/output inputs to verify, so that scoped check remains `NOT_CHECKED`.

These files are inputs for static tests. No container build or Git staging of a fixture project is needed.
