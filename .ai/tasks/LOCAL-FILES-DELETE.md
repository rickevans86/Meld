# LOCAL-FILES-DELETE

Owner: Claude · Status: released 0.9.2.124 (PR #48) · Issues disabled → temporary ID

Delete local files and folders from the device, from the Local files screen.

- Folder rows (folder view): 3-dot overflow → "Delete folder from device".
- Song rows: SongMenu gains an optional onDeleteFromDevice row → "Delete from device" (wired only from Local files).
- Confirmation dialog before deleting (plural-aware).
- LocalFilesViewModel.deleteFromDevice: SAF (local:doc:) files via DocumentsContract.deleteDocument; MediaStore (local:<id>) files via MediaStore.createDeleteRequest (Android 11+ consent through StartIntentSenderForResult; direct delete on API <30); clears DB rows and rescans.

Files: ui/screens/library/local/LocalFilesScreen.kt (folder overflow, confirm dialog, IntentSender launcher); ui/menu/SongMenu.kt (optional onDeleteFromDevice param + row); viewmodels/LocalFilesViewModel.kt (deleteFromDevice/confirmPendingDelete/cancelPendingDelete); metrolist_strings.xml (delete_from_device, delete_folder_from_device, delete_from_device_confirm; reuses existing R.string.delete). No schema change.
