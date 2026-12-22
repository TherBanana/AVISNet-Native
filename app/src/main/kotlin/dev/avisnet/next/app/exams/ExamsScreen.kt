package dev.avisnet.next.app.exams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.R
import dev.avisnet.next.app.card.long
import dev.avisnet.next.app.card.titleCased
import dev.avisnet.next.app.records.Line
import dev.avisnet.next.app.records.RecordList
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.protocol.Exam

/** Gli esami con un esito: data e luogo. I referti si leggono nell'app ufficiale. */
@Composable
fun ExamsScreen(model: DonorModel, onBack: () -> Unit) {
    RecordList(
        stringResource(R.string.exams_title),
        model.exams,
        { it },
        stringResource(R.string.exams_empty_title),
        stringResource(R.string.exams_empty_body),
        onBack,
        header = { InlineNotice(stringResource(R.string.exams_reports_elsewhere), Modifier.padding(bottom = 12.dp)) },
    ) { ExamRow(it) }
}

@Composable
private fun ExamRow(exam: Exam) {
    Line()
    Column(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(exam.date?.long() ?: stringResource(R.string.exams_undated), style = MaterialTheme.typography.titleMedium)
        exam.collectionPoint?.let { Text(it.titleCased(keepParticles = true), color = Avis.colors.muted) }
    }
}
