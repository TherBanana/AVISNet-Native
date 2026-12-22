package dev.avisnet.next.data

import dev.avisnet.next.protocol.FormCategory
import dev.avisnet.next.protocol.FormDocument
import dev.avisnet.next.protocol.FormsApi

/** The forms the province publishes. Reading only, no cache, nothing on disk. The constructor is `internal` (see [DonorRepository]). */
class FormRepository internal constructor(private val access: SignedAccess) {
    suspend fun categories(): DataResult<List<FormCategory>> = access.run { FormsApi(it.client).categories(it.credentials) }

    suspend fun documents(category: Int): DataResult<List<FormDocument>> = access.run { FormsApi(it.client).documents(it.credentials, category) }

    /** The file of [document], which must come from [documents]; `Success(null)` when it is a link or the server does not deliver it. */
    suspend fun file(document: FormDocument): DataResult<ByteArray?> = access.run { signed ->
        if (document.isFile) checkNotNull(signed.forms) { "no file transport" }.download(document.id) else null
    }
}
