# AMCC

Avis spécialisé en gastro-entérologie : invited colleagues describe an anonymous case, an AI prepares a private summary for the specialist, and the specialist writes the advice.

Spring Boot (Java 21+), SQLite, Vue 3. One JAR contains everything.

## Install on the server

```bash
./gradlew bootJar
bash deploy/install.sh
```

No `sudo` needed: AMCC runs as a systemd service of your own account. The script creates the service, the settings file `~/.config/amcc/amcc.env` and the data folder `~/.local/share/amcc`, starts the app, and prints your activation link. With `ADMIN_TOTP=true`, you will then link an authenticator app. If the link expires, use "Mot de passe oublié ?" to get a new one.

- To update the app, run the same two commands again. Settings and data are kept.
- To change settings such as Brevo: `nano ~/.config/amcc/amcc.env`, then `systemctl --user restart amcc`.
- To read the log: `journalctl --user -u amcc`.

## Before real cases

- Serve the app over HTTPS through a reverse proxy, set `APP_BASE_URL` to that address and use `MAIL_MODE=smtp`. The proxy must accept 16 MB uploads and set `X-Forwarded-For` and `X-Forwarded-Proto`.
- Set `ADMIN_TOTP=true`: the specialist account can read every case, so a password alone is thin protection online.
- Back up the database daily and keep the copy encrypted. Do not copy the live file directly; use Python's built-in SQLite backup:
  `python3 -c "import sqlite3,os; p=os.path.expanduser('~/.local/share/amcc/amcc.db'); sqlite3.connect(p).backup(sqlite3.connect('amcc-backup.db'))"`
- Confirm the CNDP formalities and the retention period. Automatic deletion is off until you set a number of days in Administration > Réglages. It only applies to closed cases.
- Lost authenticator (run on the database file): `update users set totp_enabled=false, totp_secret=null where role='ADMIN';`

## Limits

By default a colleague can have 3 cases pending and the queue holds 20 in total; both are editable in Administration > Réglages. A case is pending until the advice is given, including while details are requested. Also fixed in `CaseService.java`: 10 drafts per colleague and 5 messages in a row without a reply. The specialist gets one notification per case until it is opened, not one per message.

## Registers

The specialist's own cases, sorted into disease registers, are separate from colleagues' cases: colleagues cannot see them and they are never sent to the AI.

- A patient has an internal code (`P12`), a sex and a year of birth, and one case per register (`c4`, `mc7`). The patient is created with the first case and deleted with the last one. Two cases entered separately can be joined from either of them.
- Each register has a prefix and its own fields. A field can be shared by several registers. Both are edited in Administration > Gérer les registres; `V7__registers.sql` only holds the starting point.
- The number proposed for a new case is the highest of the register plus one.
- Import an Excel register (`.xlsx`) in Registres > Importer; a preview is shown first. Columns are recognised by title. **Columns that are not a field, such as names, are never stored**; the preview lists them. Rows with the same code are merged: the first row wins and different values are kept in a note. Without a code column, cases are numbered in the order of the file. Cases already present are never changed, so an import can be repeated.

Never commit the registers: Excel and CSV files are ignored by git.

## Notifications and emails

- Everyone can turn on notifications for their phone or browser on the Notifications page. They need HTTPS; on iPhone (iOS 16.4+), the app must first be added to the home screen from Safari.
- Specialist: a notification for each event, plus one summary email per day or week. Frequency, day and time (Morocco) are set in Administration > Réglages. No email is sent when nothing is waiting.
- Colleagues: a notification, or an immediate email if none of their devices can receive it. Invitations and password resets are always emails.
- The server must be able to reach Google, Apple, Mozilla and Microsoft push services over HTTPS. Messages are encrypted and contain only the case code.

## AI

The model and prompt can be changed in Administration > Réglages. When the model field is empty, `AI_MODEL` is used.

Any OpenAI-compatible API works through the `AI_*` settings. Ollama models tagged `cloud` send data outside the server. Likely identifiers (emails, phones, ID numbers, "Mme X") are masked before sending, but a bare name is not detected.

Ollama's default context is short (4096 tokens here). For long cases, raise it with `OLLAMA_CONTEXT_LENGTH=8192` on the Ollama service.

## Development

```bash
./gradlew test             # uses a temporary database file
cd frontend && npm run dev   # proxies /api to localhost:8090
```

- `CaseForm.java`: the clinical form fields, in one place.
- `CaseService.java`: who can see and do what, and the case statuses.
- `frontend/src/fr.ts`: interface text.
