package com.nexa.app.core.contacts

import android.content.ContentProviderOperation
import android.content.Context
import android.provider.ContactsContract
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Full address-book record loaded directly from Android's `ContactsContract`.
 */
data class SystemContactDetails(
    val contactId: Long?,
    val lookupKey: String,
    val rawContactId: Long?,
    val displayName: String,
    val phoneNumbers: List<String>,
    val emails: List<String>,
    val company: String,
    val notes: String,
    val photoUri: String?
)

/**
 * Existing Data table row IDs used by [SystemContactEditor.buildUpdateOperations]
 * so edits update existing rows in place instead of creating duplicates.
 */
data class ExistingContactDataIds(
    val structuredNameDataId: Long? = null,
    val primaryPhoneDataId: Long? = null,
    val primaryEmailDataId: Long? = null,
    val organizationDataId: Long? = null,
    val noteDataId: Long? = null
)

data class SystemContactUpdateRequest(
    val rawContactId: Long,
    val displayName: String,
    val primaryPhone: String,
    val email: String = "",
    val company: String = "",
    val notes: String = ""
)

enum class SystemContactOpKind { INSERT, UPDATE, DELETE }

data class SystemContactOpSpec(
    val kind: SystemContactOpKind,
    val mimeType: String,
    val existingDataId: Long? = null,
    val rawContactId: Long,
    val values: Map<String, Any> = emptyMap()
)

/**
 * Reads and persists real edits to Android's native system `ContactsContract` database
 * (`WRITE_CONTACTS` + `ContentResolver.applyBatch`).
 */
object SystemContactEditor {

    private const val TAG = "SystemContactEditor"

    suspend fun loadContactDetails(
        context: Context,
        contactKey: String,
        fallbackName: String,
        fallbackPhone: String,
        fallbackPhotoUri: String?
    ): SystemContactDetails = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var resolvedContactId: Long? = contactKey.toLongOrNull()
        var resolvedLookupKey = if (resolvedContactId == null) contactKey else ""
        var resolvedName = fallbackName.ifBlank { "Unknown Contact" }
        var resolvedPhoto = fallbackPhotoUri?.takeIf { it.isNotBlank() }

        // 1. Resolve CONTACT_ID via Contacts lookup / lookup key / numeric ID / phone number
        runCatching {
            val projection = arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.PHOTO_URI
            )
            val selection: String
            val args: Array<String>
            if (resolvedContactId != null) {
                selection = "${ContactsContract.Contacts._ID} = ?"
                args = arrayOf(resolvedContactId.toString())
            } else if (contactKey.isNotBlank()) {
                selection = "${ContactsContract.Contacts.LOOKUP_KEY} = ?"
                args = arrayOf(contactKey)
            } else {
                selection = "0 = 1"
                args = emptyArray()
            }
            resolver.query(ContactsContract.Contacts.CONTENT_URI, projection, selection, args, null)?.use { c ->
                if (c.moveToFirst()) {
                    resolvedContactId = c.getLong(0)
                    resolvedLookupKey = c.getString(1).orEmpty()
                    resolvedName = c.getString(2)?.takeIf { it.isNotBlank() } ?: resolvedName
                    resolvedPhoto = c.getString(3)?.takeIf { it.isNotBlank() } ?: resolvedPhoto
                }
            }
        }

        // Fallback lookup by phone number if lookupKey didn't match
        if (resolvedContactId == null && fallbackPhone.isNotBlank()) {
            runCatching {
                val uri = ContactsContract.PhoneLookup.CONTENT_FILTER_URI.buildUpon()
                    .appendPath(fallbackPhone)
                    .build()
                resolver.query(
                    uri,
                    arrayOf(
                        ContactsContract.PhoneLookup.CONTACT_ID,
                        ContactsContract.PhoneLookup.LOOKUP_KEY,
                        ContactsContract.PhoneLookup.DISPLAY_NAME,
                        ContactsContract.PhoneLookup.PHOTO_URI
                    ),
                    null,
                    null,
                    null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        resolvedContactId = c.getLong(0)
                        resolvedLookupKey = c.getString(1).orEmpty()
                        resolvedName = c.getString(2)?.takeIf { it.isNotBlank() } ?: resolvedName
                        resolvedPhoto = c.getString(3)?.takeIf { it.isNotBlank() } ?: resolvedPhoto
                    }
                }
            }
        }

        val contactId = resolvedContactId
        if (contactId == null) {
            return@withContext SystemContactDetails(
                contactId = null,
                lookupKey = resolvedLookupKey,
                rawContactId = null,
                displayName = resolvedName,
                phoneNumbers = listOfNotNull(fallbackPhone.takeIf { it.isNotBlank() }),
                emails = emptyList(),
                company = "",
                notes = "",
                photoUri = resolvedPhoto
            )
        }

        // 2. Resolve writable RawContact ID
        var rawContactId: Long? = null
        runCatching {
            resolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts._ID),
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(contactId.toString()),
                "${ContactsContract.RawContacts._ID} ASC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    rawContactId = c.getLong(0)
                }
            }
        }

        // 3. Query StructuredName, Phones, Emails, Organization, and Notes from Data table
        val phones = linkedSetOf<String>()
        val emails = linkedSetOf<String>()
        var company = ""
        var notes = ""

        runCatching {
            resolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.Data.DATA1,
                    ContactsContract.Data.DATA4
                ),
                "${ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    val mime = c.getString(0).orEmpty()
                    val data1 = c.getString(1)?.trim().orEmpty()
                    when (mime) {
                        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotBlank()) resolvedName = data1
                        }
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotBlank()) phones.add(data1)
                        }
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotBlank()) emails.add(data1)
                        }
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                            if (company.isBlank() && data1.isNotBlank()) company = data1
                        }
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> {
                            if (notes.isBlank() && data1.isNotBlank()) notes = data1
                        }
                    }
                }
            }
        }

        if (phones.isEmpty() && fallbackPhone.isNotBlank()) {
            phones.add(fallbackPhone)
        }

        return@withContext SystemContactDetails(
            contactId = contactId,
            lookupKey = resolvedLookupKey,
            rawContactId = rawContactId,
            displayName = resolvedName,
            phoneNumbers = phones.toList(),
            emails = emails.toList(),
            company = company,
            notes = notes,
            photoUri = resolvedPhoto
        )
    }

    /**
     * Pure batch operation planner for Name, Phone, Email, Company, and Notes in `ContactsContract.Data`.
     * Determines INSERT vs UPDATE vs DELETE rows deterministically without Android framework stubs.
     */
    fun buildUpdateOpSpecs(
        request: SystemContactUpdateRequest,
        existingIds: ExistingContactDataIds
    ): List<SystemContactOpSpec> {
        val specs = mutableListOf<SystemContactOpSpec>()
        val cleanName = request.displayName.trim()
        val cleanPhone = request.primaryPhone.trim()
        val cleanEmail = request.email.trim()
        val cleanCompany = request.company.trim()
        val cleanNotes = request.notes.trim()

        // 1. StructuredName
        if (cleanName.isNotBlank()) {
            specs.add(
                SystemContactOpSpec(
                    kind = if (existingIds.structuredNameDataId != null) SystemContactOpKind.UPDATE else SystemContactOpKind.INSERT,
                    mimeType = ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                    existingDataId = existingIds.structuredNameDataId,
                    rawContactId = request.rawContactId,
                    values = mapOf(
                        ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME to cleanName,
                        ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME to cleanName,
                        ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME to ""
                    )
                )
            )
        }

        // 2. Primary Phone
        if (cleanPhone.isNotBlank()) {
            val existingPhoneId = existingIds.primaryPhoneDataId
            specs.add(
                SystemContactOpSpec(
                    kind = if (existingPhoneId != null) SystemContactOpKind.UPDATE else SystemContactOpKind.INSERT,
                    mimeType = ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                    existingDataId = existingPhoneId,
                    rawContactId = request.rawContactId,
                    values = if (existingPhoneId != null) {
                        mapOf(ContactsContract.CommonDataKinds.Phone.NUMBER to cleanPhone)
                    } else {
                        mapOf(
                            ContactsContract.CommonDataKinds.Phone.NUMBER to cleanPhone,
                            ContactsContract.CommonDataKinds.Phone.TYPE to ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                        )
                    }
                )
            )
        }

        // 3. Primary Email
        if (cleanEmail.isNotBlank()) {
            val existingEmailId = existingIds.primaryEmailDataId
            specs.add(
                SystemContactOpSpec(
                    kind = if (existingEmailId != null) SystemContactOpKind.UPDATE else SystemContactOpKind.INSERT,
                    mimeType = ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                    existingDataId = existingEmailId,
                    rawContactId = request.rawContactId,
                    values = if (existingEmailId != null) {
                        mapOf(ContactsContract.CommonDataKinds.Email.ADDRESS to cleanEmail)
                    } else {
                        mapOf(
                            ContactsContract.CommonDataKinds.Email.ADDRESS to cleanEmail,
                            ContactsContract.CommonDataKinds.Email.TYPE to ContactsContract.CommonDataKinds.Email.TYPE_HOME
                        )
                    }
                )
            )
        } else if (existingIds.primaryEmailDataId != null) {
            specs.add(
                SystemContactOpSpec(
                    kind = SystemContactOpKind.DELETE,
                    mimeType = ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                    existingDataId = existingIds.primaryEmailDataId,
                    rawContactId = request.rawContactId
                )
            )
        }

        // 4. Company / Organization
        if (cleanCompany.isNotBlank()) {
            val existingOrgId = existingIds.organizationDataId
            specs.add(
                SystemContactOpSpec(
                    kind = if (existingOrgId != null) SystemContactOpKind.UPDATE else SystemContactOpKind.INSERT,
                    mimeType = ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                    existingDataId = existingOrgId,
                    rawContactId = request.rawContactId,
                    values = if (existingOrgId != null) {
                        mapOf(ContactsContract.CommonDataKinds.Organization.COMPANY to cleanCompany)
                    } else {
                        mapOf(
                            ContactsContract.CommonDataKinds.Organization.COMPANY to cleanCompany,
                            ContactsContract.CommonDataKinds.Organization.TYPE to ContactsContract.CommonDataKinds.Organization.TYPE_WORK
                        )
                    }
                )
            )
        } else if (existingIds.organizationDataId != null) {
            specs.add(
                SystemContactOpSpec(
                    kind = SystemContactOpKind.DELETE,
                    mimeType = ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                    existingDataId = existingIds.organizationDataId,
                    rawContactId = request.rawContactId
                )
            )
        }

        // 5. Notes
        if (cleanNotes.isNotBlank()) {
            specs.add(
                SystemContactOpSpec(
                    kind = if (existingIds.noteDataId != null) SystemContactOpKind.UPDATE else SystemContactOpKind.INSERT,
                    mimeType = ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                    existingDataId = existingIds.noteDataId,
                    rawContactId = request.rawContactId,
                    values = mapOf(ContactsContract.CommonDataKinds.Note.NOTE to cleanNotes)
                )
            )
        } else if (existingIds.noteDataId != null) {
            specs.add(
                SystemContactOpSpec(
                    kind = SystemContactOpKind.DELETE,
                    mimeType = ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                    existingDataId = existingIds.noteDataId,
                    rawContactId = request.rawContactId
                )
            )
        }

        return specs
    }

    /**
     * Converts [buildUpdateOpSpecs] into Android `ContentProviderOperation` batch entries for `ContactsContract.Data`.
     */
    fun buildUpdateOperations(
        request: SystemContactUpdateRequest,
        existingIds: ExistingContactDataIds
    ): ArrayList<ContentProviderOperation> {
        val ops = ArrayList<ContentProviderOperation>()
        for (spec in buildUpdateOpSpecs(request, existingIds)) {
            when (spec.kind) {
                SystemContactOpKind.INSERT -> {
                    val builder = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, spec.rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, spec.mimeType)
                    spec.values.forEach { (k, v) -> builder.withValue(k, v) }
                    ops.add(builder.build())
                }
                SystemContactOpKind.UPDATE -> {
                    val dataId = spec.existingDataId ?: continue
                    val builder = ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                        .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(dataId.toString()))
                    spec.values.forEach { (k, v) -> builder.withValue(k, v) }
                    ops.add(builder.build())
                }
                SystemContactOpKind.DELETE -> {
                    val dataId = spec.existingDataId ?: continue
                    ops.add(
                        ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                            .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(dataId.toString()))
                            .build()
                    )
                }
            }
        }
        return ops
    }

    suspend fun saveSystemContactEdits(
        context: Context,
        request: SystemContactUpdateRequest
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val existing = queryExistingDataIds(resolver, request.rawContactId)
            val ops = buildUpdateOperations(request, existing)
            if (ops.isNotEmpty()) {
                resolver.applyBatch(ContactsContract.AUTHORITY, ops)
            }
            Unit
        }.onFailure { err ->
            Log.e(TAG, "Failed to update system contact rawContactId=${request.rawContactId}", err)
        }
    }

    private fun queryExistingDataIds(
        resolver: android.content.ContentResolver,
        rawContactId: Long
    ): ExistingContactDataIds {
        var nameId: Long? = null
        var phoneId: Long? = null
        var emailId: Long? = null
        var orgId: Long? = null
        var noteId: Long? = null

        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID, ContactsContract.Data.MIMETYPE),
            "${ContactsContract.Data.RAW_CONTACT_ID} = ?",
            arrayOf(rawContactId.toString()),
            "${ContactsContract.Data._ID} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                when (c.getString(1).orEmpty()) {
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> if (nameId == null) nameId = id
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> if (phoneId == null) phoneId = id
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (emailId == null) emailId = id
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> if (orgId == null) orgId = id
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> if (noteId == null) noteId = id
                }
            }
        }
        return ExistingContactDataIds(
            structuredNameDataId = nameId,
            primaryPhoneDataId = phoneId,
            primaryEmailDataId = emailId,
            organizationDataId = orgId,
            noteDataId = noteId
        )
    }
}
