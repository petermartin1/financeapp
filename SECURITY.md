# Security Documentation

## Database Encryption & Master Password Vault

The local H2 database (`~/.financeapp/finance.mv.db`) is encrypted at rest and **sealed by a key
derived from your master password** — it cannot be opened without that password (or a recovery
key). This is the app's primary at-rest protection.

### How it works (envelope encryption)

- A random 256-bit **Data Encryption Key (DEK)** is the database's encryption secret.
- The DEK is never stored in the clear. It is **wrapped** (encrypted) with **AES-256-GCM** under a
  **Key-Encryption-Key (KEK)** derived from your master password via **Argon2id**
  (memory-hard: 64 MiB, 3 iterations, parallelism 4).
- A separate, optional copy of the DEK is wrapped under a high-entropy **recovery key** so a
  forgotten password is recoverable. The recovery key is shown once at setup; store it safely.
- All of this lives in `~/.financeapp/vault.json` (only encrypted material; written atomically
  with owner-only `0600` permissions). The OS keystore is **no longer used to hold the DB key**.
- On every launch the master password is required: it derives the KEK, unwraps the DEK, and opens
  the database. A wrong password fails the AES-GCM authentication tag and yields nothing.
- The vault auto-locks after idle inactivity, and online guessing is throttled by the existing
  lockout/backoff (5 attempts → exponential backoff).

Implementation: `com.financeapp.security.vault.KeyVault` and the `security.vault` package.

### Full backups (`.fabackup`)
A full backup (Backup & Export → Create Backup) is a zip of the still-AES-encrypted database
(taken with H2 `BACKUP TO`, so it is consistent while the app runs), `finance.config` (the
key-derivation salt) and `vault.json` (the sealed DEK). Nothing in it is plaintext, so it is exactly
as strong as the master password — and recovery key — **in use when it was made**; changing the
password later does not re-key old backups.

Restore checks the file, unlocks the backup's vault with the password or recovery key, and opens
the backup's database to prove it decrypts, then stages it in `~/.financeapp/restore-pending/`.
The swap happens on the next launch, before the vault or database is opened
(`PendingRestore.apply`): the current files are first copied to `~/.financeapp/pre-restore-<id>/`
(kept, never deleted), then replaced. A failed swap is rolled back, each new attempt makes a fresh copy
of the current files, and the user is told and can cancel the restore. Implementation: `com.financeapp.data.backup.FullBackupService`.
App preferences are not part of a backup.

### What this protects against
- A stolen/copied database file, stolen disk, or leaked backup — useless without the password.
- Other OS accounts, and same-user processes **while the app is closed** (nothing on disk or in
  the keystore can open the DB without the password).
- Offline brute force — throttled by Argon2id's per-guess cost.
- Tampering with the vault — detected by AES-GCM authentication.

### Known limitations (inherent to a local desktop app)
- **Malware running as you while the app is unlocked** can read the DEK/plaintext from process
  memory (the JVM cannot truly `mlock`). Note that locking (manual or idle auto-lock) currently
  only gates the UI and forgets the vault's copy of the DEK: the open database connection, cached
  screen data, and background services (price refresh, snapshots) stay live until the app exits.
  Quit the app — don't just lock it — when you step away from an untrusted machine.
- **A weak master password** caps the real strength — Argon2id raises per-guess cost but cannot
  rescue low entropy. A strength policy enforces a minimum (12 chars or a 4-word passphrase).
- **No hardware-bound keys** (Secure Enclave/TPM) on desktop JVM.
- **Swap/hibernation** can page decrypted data to disk — enable OS full-disk encryption
  (FileVault on macOS, BitLocker on Windows) for defense in depth.
- The recovery key is a second full-power credential; it must be stored securely by the user. Copying
  it from the app clears it from the clipboard after a minute, but a clipboard manager may keep it.
- `~/.financeapp/logs/error.log` is plain text. Database error messages and quoted names are left out
  of it, it is readable only by its owner, and it is limited to 1 MB plus one older file. A log written
  before December 2026 may still hold such details; it is safe to delete.

## Bank logins

The app has no bank connections and stores no bank logins; statements are imported from files. Versions
before 2026-12-26 had a Connections screen (OFX Direct Connect) that kept bank passwords in the OS
keystore. When a database from such a version is opened, those saved logins are deleted (the Keychain
items on macOS, the encrypted files elsewhere) and so are the connection tables. If the keystore refuses, the app
tries again at the next start. Implementation: `BankConnectionsRemoval` and `BankLoginCleanup`.

## Security Best Practices

### For Users

1. **Use a Strong Master Password**: It is what protects your financial data
2. **Keep Software Updated**: Security patches are released regularly

### For Developers

1. **Never Log Passwords**, names or amounts
2. **Test Security**: Run security test suite regularly

## Threat Model

### Threats We Protect Against

| Threat | Protection | Effectiveness |
|--------|------------|---------------|
| Brute force attacks | Argon2id + unlock lockout with exponential backoff | ✅ High |
| Network interception | HTTPS; only ticker symbols are sent, for price quotes | ✅ High |
| Command injection | Input validation + tests | ✅ High |
| Unauthorized access | Encrypted database | ✅ High |

### Threats Outside Our Control

| Threat | Why | Recommendation |
|--------|-----|----------------|
| Phishing attacks | User behavior | Verify you're using legitimate app |
| Keyloggers/malware | OS-level compromise | Use antivirus, keep OS updated |
| Physical access to unlocked device | User responsibility | Use OS-level screen lock |

## Security Features Implemented

### Authentication & Access Control
- ✅ Encrypted database (H2 with AES), sealed by a master-password-derived key (see top section)
- ✅ Argon2id key derivation for the master password (64 MiB, t=3, p=4); envelope-encrypted DEK
- ✅ Recovery key for forgotten-password recovery
- ✅ Master password required on every launch + idle auto-lock
- ✅ Unlock attempt limit (5 attempts, then exponential backoff)

### Network Security
- ✅ HTTPS-only connections
- ✅ Price quotes from Yahoo Finance are the only thing fetched

### Data Protection
- ✅ Passwords never in database
- ✅ Database error details and quoted names left out of the error log

### Audit & Monitoring
- ✅ Security event logging (console and in-memory only, for troubleshooting; not persisted to disk)

### Input Validation
- ✅ Shell command injection prevention
- ✅ Path traversal prevention
- ✅ Null byte filtering
- ✅ Control character filtering
- ✅ Length limits on inputs
- ✅ Comprehensive security test suite

## Compliance Notes

### Data Storage
- **Location**: Local only (no cloud sync)
- **Encryption**: AES-256 (database), AES-256-GCM (sealed database key)
- **Passwords**: The master password is never stored, and no bank passwords are kept

### Network Communication
- **Protocol**: HTTPS only
- **Credentials**: None are sent

### Logging
- **Passwords**: Never logged
- **Events**: Stored in memory only (max 1000 events)
- **Retention**: Cleared on app restart

## Reporting Security Issues

If you discover a security vulnerability:

1. **Do NOT** open a public GitHub issue, pull request or discussion.
2. Report it privately through GitHub: on the repository's **Security** tab choose
   **Report a vulnerability** (or go to
   https://github.com/petermartin1/financeapp/security/advisories/new). Only the maintainer
   can see the report.
3. Include:
   - Description of the vulnerability
   - Steps to reproduce
   - Potential impact
   - Suggested fix (if any)

## Security Roadmap

### Future Enhancements (Optional)
Tracked in [`TODO.md`](TODO.md): Touch ID / Windows Hello unlock is open (low priority). Plaid,
hardware-bound keys, a second unlock factor and field-level encryption were considered and
decided against; the reasons are in TODO.md's "Decided against" section.

## References

- OWASP Top 10: https://owasp.org/www-project-top-ten/
