# Delivery, Security, Architecture Hygiene & Git Rules

## Confidentiality & Repository Hygiene
- Keep repository names, descriptions, code comments, docs, and commit messages completely neutral. Never mention employer, client, or assessment names.
- Never commit assessment brief documents, private keys, or live user/secret files into the repository.

## Air-Gapped Container & Compose Delivery
- Build **every** container image explicitly for `linux/amd64` (e.g., `docker buildx build --platform linux/amd64`). Never ship `arm64`-only images.
- Pin all base images by exact version tag (or digest); never use `:latest`.
- Ensure a single Docker Compose setup starts PostgreSQL, **two** backend instances, a load balancer exposing the API on port `8080`, and the frontend console.
- Stay within the target host envelope: Linux `x86_64`, 2 CPU cores, 6 GB RAM, 20 GB disk total.
- Enforce least privilege in Compose and Dockerfiles:
  - No `privileged: true`
  - No `network_mode: host`
  - No `cap_add`
  - No Docker socket mounts (`/var/run/docker.sock`)
  - No host bind mounts outside the bundle directory
  - Run application containers as non-root users where practical.
- Supply environment-specific values and the seed-users JSON file strictly at deploy time via environment variables or mounted files. Never bake secrets or user files into images.
- Offline packaging script must rely only on standard Linux tools on the target (`docker`, `docker compose`, `tar`, `gzip`, `cat`, `sha256sum`), keep every release file under 2 GB, include both `v1.0.0` and `v1.1.0` images, and generate `SHA256SUMS`.

## Code Clarity & Git Workflow
- Prefer clear, direct, idiomatic code over premature abstractions or deep wrapper hierarchies so every critical path is easy to trace and modify manually.
- Commit in small, logical increments with commit messages explaining **what** changed and **why**. Never squash commits.
- Tag the first complete release `v1.0.0` before starting `v1.1.0` changes.