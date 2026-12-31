# MedPulse launch checklist

Keep distribution paused while completing this list. The pull request does not change the live database, revoke old credentials, replace published APKs or remove old files from Git history.

## 1. Protect existing students first

- Pause the existing download page and debug release distribution. Preserve your private records of past versions and signing certificates.
- Review deployed Firestore rules and usage now. If shared access is open, plan an approved cutover after provisioning and testing verified memberships. Do not change live rules during draft review. Check for broader overlapping grants. Preserve unrelated production rules and collections.
- Rotate previously distributed Gemini developer keys. Review usage and billing. Retire trust in the old debug certificate in OAuth and API restrictions as part of the cutover. Coordinate this with student recovery so existing students retain a way to log in.
- Never tell students to uninstall or clear storage until they have a verified recovery path. The old app can report success prematurely. Keep it installed on the original phone. Compare actual server records with the phone, including older attendance, exam dates, tasks and assignments past the old caps. Preserve missing records separately. Chats, local reminders, photos, drafts and guest data are outside the academic restore guarantee.
- Test restoration on a separate device with the same account and the new signer. The package remains `com.example`. Changing the certificate prevents an ordinary in-place update. The new app deliberately ignores the old mixed-account database. No automatic transfer of offline-only legacy data is provided. If recovery is incomplete, stop the rollout and plan a verified export/import first.

## 2. Configure release signing privately

1. In Android Studio, choose Build > Generate Signed Bundle / APK > APK > Create new. Use alias `upload`. Save the keystore outside the repo, use strong passwords, and keep an encrypted offline backup. Never send key material or passwords in chat.
2. Run `keytool -list -v -keystore "C:\private\medpulse.jks" -alias upload` using your real path. Register SHA-1 and SHA-256 in Firebase Project Settings for the Android app. Download the refreshed Google services configuration, verify the package and OAuth client, and replace `app/google-services.json` before the release build. Test Google sign-in on a separate device.
3. In GitHub Settings > Environments, create **production**. Limit deployment to reviewed version tags and configure required approval where available. Restrict tag creation and workflow edits. Store the following in this environment.

| Type | Name | Value |
|---|---|---|
| Secret | RELEASE_KEYSTORE_BASE64 | Entire new keystore as one Base64 string |
| Secret | STORE_PASSWORD | Store password |
| Secret | KEY_PASSWORD | Private key password |
| Variable | SIGNER_SHA256 | New certificate SHA-256 in lowercase without colons |
| Optional variable | AI_PROXY_URL | Function URL ending in /medpulseAI/ |

On Windows, use PowerShell locally to copy the keystore for the secret field. Clear the clipboard after pasting. Disable clipboard history and syncing beforehand.

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("C:\private\medpulse.jks")) | Set-Clipboard
```

## 3. Provision batch access

Assignments, assessments, exams, notices and class timetable are shared by the batch. Individual completion, study goals, attendance and personal plans remain private. A guest can join with no visible Google sign-in, using Firebase anonymous authentication in the background. All verified batch members can publish and edit shared assignments and assessments, including those created by another verified member of that same batch. The authenticated UID of the last contributing editor must match the write; the user-entered display name is not identity proof. The other shared kinds retain author/moderator-only edits. Collaborative items retain an immutable creatorUid and authorUid identifies the last contributor. Only that original creator or a trusted moderator can delete the item. Legacy items initialize creatorUid from their previous authorUid on first modern write; old clients do not send this field and must be migrated before cutover. A verified enrollment is required even for the original creator. Personal completion/attendance remains separate.

In an approved test project, enable Anonymous Authentication. For each batch, provision a high-entropy random invitation code (24–64 URL-safe characters) as a document ID at `batch_invites/{batchKey}/codes/{code}`. Set `active: true` and `validUntil` to a future Firestore timestamp. Distribute the code only to verified classmates. Do not use the public Custom Channel Code as an invitation. Expire or deactivate invitations when appropriate; remove existing membership separately when access ends. Registered representatives and admins must be assigned by trusted Console/Admin SDK operators at `batch_memberships/{batchKey}/members/{firebaseUid}`. Anonymous users cannot elevate roles or access private cloud records. Guest personal records remain local.

After emulator tests pass, review actual live rules, verify recovery, and test the approved rollout in a separate Firebase project first. Verify two students (including a guest) can join, publish, and see the same assignment and timetable; verify personal completion and study goals remain separate and outsider access is denied. Existing clients may show permission errors after cutover; plan migration before changing production. The membership documents must be provisioned or students must join using verified batch-specific invitations BEFORE cutover. A personal or displayed college/year/batch preference is not proof of enrollment. Confirm both peer editing and visibility of revised title/date/contribution across two devices; older client listener behavior must be checked. Do not change live rules, migrate, or remove records until impact review and controlled pilot pass. Do not follow old prompts to enable public access.

## 4. Optional AI

The app defaults to offline parsing. For cloud processing, review student consent, document handling, billing and the selected models. Use a Firebase project configured for Functions billing and the Gemini API. In a trusted checkout run the following with the intended project ID.

```powershell
npm --prefix functions install
firebase functions:secrets:set GEMINI_API_KEY --project PROJECT_ID
firebase deploy --only functions:medpulseAI --project PROJECT_ID
```

Set AI_PROXY_URL to the deployed HTTPS cloudfunctions.net URL with a trailing slash. Rebuild the app. Test sign-in and an innocuous sample. The initial limits are 10 requests per UID and 300 total per UTC day. Retries and failed upstream calls consume quota. These limits do not guarantee a spending ceiling. Configure billing alerts. App Check enforcement is separate and has not been enabled.

## 5. Pilot before tagging

- Require successful Android tests, lint, debug assembly, backend tests and Firestore emulator checks. Build a private signed candidate in Android Studio with the same certificate. The automatic publishing workflow is for public releases.
- Test two accounts on one phone. Sign out, switch accounts and restart offline. Check chats, attendance, profile, reminders and scheduled actions. Switch back and verify the first account.
- Test a student, a representative and an unrelated account. Verify shared edits and deletes are restricted. Verify individual planner edits remain private. Confirm denied actions show understandable feedback.
- Back up more than 60 assignments and 250 attendance entries, restore on a clean second device, repeat restore, and compare counts, authors, completion flags, overrides and timestamps. Test offline backup failures.
- Test installation, Google login, calendar, camera and reminders with permissions denied and granted. Reject wrong-signer and older APKs. Test a higher version signed by the same new key.
- Confirm the version code (10000 plus workflow run number) exceeds every earlier production code. Use an increasing numeric tag such as `v4.0.0` only after approval. The workflow publishes MedPulse.apk and its checksum. Confirm the website points to the verified release before reopening downloads.

References: [Android signing](https://developer.android.com/studio/publish/app-signing), [Google login](https://firebase.google.com/docs/auth/android/google-signin), [Firestore rules](https://firebase.google.com/docs/rules/insecure-rules), [Functions secrets](https://firebase.google.com/docs/functions/config-env).
