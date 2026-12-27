# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Personal finance app built with Kotlin/Compose Multiplatform. Replaces Quicken functionality with a local-first, privacy-focused design. **Targets desktop (JVM) only** — the `shared` module declares only the `jvm("desktop")` target, and the only application module is `desktopApp`. There is no Android (or iOS) module or build.

## Build Commands

```bash
# Run the test suite
./gradlew :shared:desktopTest
```

> The schema is defined as Exposed table objects in Kotlin (see below), so there is no
> code-generation step.

## Architecture

### Key Technologies
- **Database**: **Exposed ORM (typed Kotlin DSL) over H2**, an embedded JVM SQL database, with H2's built-in AES encryption. Foreign-key enforcement is ON, so delete paths must hand-clean child rows.

> Note: `expect`/`actual` scaffolding (e.g. `DatabaseDriverFactory`, `EncryptionKeyManager`)
> remains, but only the desktop `actual`s exist. H2 is JVM-only and **cannot** run on
> Android/iOS — moving off desktop would require migrating the persistence layer (e.g. to
> SQLite/SQLDelight). The desktop-only choice is deliberate.

### Database Schema
Defined as Exposed table objects in `shared/src/commonMain/kotlin/com/financeapp/db/schema/Tables.kt`
(table objects are plural, e.g. `Accounts`, `Transactions`, `Categories`).

Amounts stored as integers (cents) to avoid floating-point issues.

### Data Storage Locations
- **Desktop**: `~/.financeapp/finance.mv.db` (H2, opened with `jdbc:h2:...;CIPHER=AES`)

## Code Conventions

- Package base: `com.financeapp`
- Use integer cents for monetary amounts (`Long`), never `Double`
- Date/time stored as Unix timestamps (milliseconds)

## Future Integrations
- **Bank sync**: Plaid API (requires API keys)
- **Stock quotes**: Yahoo Finance or Alpha Vantage

## Encryption
The H2 database is encrypted at rest with AES (`CIPHER=AES`) and **sealed by the user's master
password** via envelope encryption: a random Data Encryption Key (the H2 file secret) is wrapped
with AES-256-GCM under an Argon2id key derived from the master password, plus an optional wrap
under a recovery key. The vault lives at `~/.financeapp/vault.json`; the OS keystore no longer
holds the DB key. The master password is required on every launch and the DB is opened only after
unlock. Core code: `com.financeapp.security.vault.KeyVault` (and the `security.vault` package);
the unlock gate is `VaultViewModel` driving `App.kt`. `EncryptionKeyManager` is retained only for
the one-time migration of an existing keystore key into the vault. The app keeps no bank logins
(`BankLoginCleanup` deletes those saved by older versions). See `SECURITY.md` for the full design, threat
model, and limitations.
