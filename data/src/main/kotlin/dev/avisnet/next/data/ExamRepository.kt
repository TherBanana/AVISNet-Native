package dev.avisnet.next.data

import dev.avisnet.next.protocol.Exam
import dev.avisnet.next.protocol.ExamsApi
import dev.avisnet.next.protocol.isFlagOn

/**
 * The lab exams of the donor that have a result. Reading only, no cache, nothing on disk. The constructor is `internal`
 * (see [DonorRepository]).
 */
class ExamRepository internal constructor(private val access: SignedAccess) {
    /**
     * The exams, the most recent first (those without a date last). A province that hides the archive
     * (`provinceHideEntityArchive`) shows only the last one, like the official app.
     */
    suspend fun list(): DataResult<List<Exam>> = access.run { signed ->
        val api = ExamsApi(signed.client)
        if (signed.config.isFlagOn("provinceHideEntityArchive")) {
            listOfNotNull(api.last(signed.credentials))
        } else {
            api.list(signed.credentials).sortedWith(compareByDescending(nullsFirst()) { it.date })
        }
    }
}
