---
key: getting-started
title: Installation and first sign-in
group: Getting started
order: 3.5
status: active
last_updated: 2026-11-01
---

# Installation and first sign-in

If your team has already deployed HG SDLC, get the address and an account from your administrator, then proceed to [your first workflow](journeys/first-project.md). GitVerse Pages hosts this handbook; the application itself runs separately.

## Choose an installation method

| Method | When to use it | Requirements |
| --- | --- | --- |
| From source | For exploration and development | Git, Java 21, Node.js 22 from `.nvmrc`, npm; Docker Compose for PostgreSQL |
| [CLI](capabilities/operations/cli.md) | To run a ready-made JAR without building | Java 21+, Node.js 18+ and npm, a distribution server address from your administrator |
| [Docker Compose](../../user-guide/getting-started/docker-installation.md) | For a prepared server installation | Application images, database configuration, and agent credentials |

Below, we walk through a local installation from source on Linux, macOS, or Windows with WSL. To use AI nodes, also install and authenticate your chosen agent on the backend machine.

## 1. Get the source code

```bash
git clone https://gitverse.ru/kakvsbere/hgsdlc.git
cd hgsdlc
```

## 2. Start PostgreSQL

From the repository root:

```bash
docker compose -f deploy/compose.dev.yaml up -d
docker compose -f deploy/compose.dev.yaml ps
```

The local configuration uses `localhost:5432`, the database and user `hgsdlc`, and the password `hgsdlc`. These are development settings. Wait until the container is ready.

## 3. Start the backend

From the repository root:

```bash
cd backend
export HGSDLC_SECRET_STORE_ENCRYPTION_KEY='<saved Base64 key>'
SPRING_PROFILES_ACTIVE=local,postgres ./gradlew bootRun
```

Generate the key once with `openssl rand -base64 32` and keep it for subsequent starts; see the [local installation guide](../../user-guide/getting-started/local-installation.md#настроить-external-gates). Leave the terminal open. Check that Gradle uses Java 21. Database migrations are applied when the application starts.

## 4. Start the UI

In a second terminal, from the repository root:

```bash
cd frontend
npm ci
npm run dev
```

Open the address shown by Vite; the default is `http://localhost:5173`.

## 5. Check the installation

In a third terminal:

```bash
curl -fsS http://localhost:8080/actuator/health
```

Expect `status: UP` in the JSON response. Sign in to the UI as `admin` with the password `admin`. These credentials are for local development only; use personal accounts in a shared installation.

Empty project and run lists are normal for a new installation. Next, [configure an agent, the catalog, and your first project](journeys/first-project.md).

## If the application does not start

| Symptom | What to check |
| --- | --- |
| Database connection error | Container readiness, availability of port 5432, and the `local,postgres` profile |
| Java version error | The output of `java -version` and whether Java 21 is selected |
| The UI opens, but requests fail | The backend log and the `/actuator/health` response on port 8080 |
| The UI port is in use | The actual address in the Vite output |
| No models are available | Agent installation, authentication, and settings on the backend machine |

## Stopping

Stop the backend and UI with `Ctrl+C`. Then stop PostgreSQL from the repository root:

```bash
docker compose -f deploy/compose.dev.yaml down
```

PostgreSQL data remains in the volume. For a quick check, you can use [H2 mode](../../user-guide/getting-started/local-installation.md#быстрый-режим-h2), but its in-memory data is not retained after stopping the backend.
