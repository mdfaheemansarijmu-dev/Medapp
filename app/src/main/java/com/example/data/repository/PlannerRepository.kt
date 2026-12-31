package com.example.data.repository

import com.example.data.local.PlannerDao
import com.example.data.model.*
import com.example.data.sync.FirestoreSyncManager
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PlannerRepository(private val plannerDao: PlannerDao) {

    private val timetableMutex = Mutex()
    private val syncManager = FirestoreSyncManager(plannerDao)

    val cloudSyncActive: StateFlow<Boolean> = syncManager.isActive
    val cloudSyncError: StateFlow<String?> = syncManager.lastError

    fun startCloudSync(uid: String) {
        syncManager.startSync(uid)
    }

    fun stopCloudSync() {
        syncManager.stopSync()
    }

    suspend fun forceResyncCloud(uid: String) {
        syncManager.forceResync(uid)
    }

    // Read Room directly. UI flows can be filtered or inactive during a backup.
    suspend fun writeAcademicBackup(db: com.google.firebase.firestore.FirebaseFirestore, uid: String) {
        val user = db.collection("users").document(uid)
        suspend fun <T : Any> write(name: String, rows: List<T>, id: (T) -> String) {
            for (chunk in rows.chunked(400)) {
                check(com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid == uid)
                val batch = db.batch()
                chunk.forEach { row -> batch.set(user.collection(name).document(id(row)), row) }
                batch.commit().await()
            }
        }
        write("timetable_classes", plannerDao.getAllTimetableClassesOnce()) { it.firestoreId }
        write("attendance_records", plannerDao.getAllAttendanceRecordsOnce()) { it.firestoreId }
        write("completed_syllabus_topics", plannerDao.getAllCompletedTopicsOnce()) { it.firestoreId }
        write("assignments", plannerDao.getAllAssignmentsOnce()) { it.firestoreId }
        write("assessments", plannerDao.getAllAssessmentsOnce()) { it.firestoreId }
        write("study_tasks", plannerDao.getAllStudyTasksOnce()) { it.firestoreId }
        write("exams", plannerDao.getAllExamsOnce()) { it.firestoreId }
        write("planner_tasks", plannerDao.getAllPlannerTasksOnce()) { it.firestoreId }
        write("schedule_overrides", plannerDao.getAllScheduleOverridesOnce()) { it.firestoreId }
    }

    suspend fun restoreAcademicBackup(db: com.google.firebase.firestore.FirebaseFirestore, uid: String) {
        val user = db.collection("users").document(uid)
        suspend fun restore(name: String, legacy: String? = null, save: suspend (String, Map<String, Any?>) -> Unit) {
            val source = com.google.firebase.firestore.Source.SERVER
            var snapshot = user.collection(name).get(source).await()
            if (snapshot.isEmpty && legacy != null) snapshot = user.collection(legacy).get(source).await()
            for (doc in snapshot) {
                check(com.example.AccountScope.uid() == uid)
                save(doc.id, doc.data)
            }
        }
        restore("timetable_classes", "timetable") { id, data ->
            val local = plannerDao.getTimetableClassByFirestoreId(id)
            plannerDao.insertClass(FirestoreSyncManager.mapToTimetableClass(data, id, local?.id))
        }
        restore("attendance_records", "attendance") { id, data ->
            val local = plannerDao.getAttendanceRecordByFirestoreId(id)
            plannerDao.insertAttendanceRecord(FirestoreSyncManager.mapToAttendanceRecord(data, id, local?.id))
        }
        restore("completed_syllabus_topics") { id, data ->
            val local = plannerDao.getCompletedTopicByFirestoreId(id)
            plannerDao.insertCompletedTopic(FirestoreSyncManager.mapToCompletedTopic(data, id, local?.id))
        }
        restore("assignments") { id, data ->
            val local = plannerDao.getAssignmentByFirestoreId(id)
            plannerDao.insertAssignment(FirestoreSyncManager.mapToAssignment(data, id, local?.id))
        }
        restore("assessments") { id, data ->
            val local = plannerDao.getAssessmentByFirestoreId(id)
            plannerDao.insertAssessment(FirestoreSyncManager.mapToAssessment(data, id, local?.id))
        }
        restore("study_tasks") { id, data ->
            val local = plannerDao.getStudyTaskByFirestoreId(id)
            plannerDao.insertStudyTask(FirestoreSyncManager.mapToStudyTask(data, id, local?.id))
        }
        restore("exams") { id, data ->
            val local = plannerDao.getExamByFirestoreId(id)
            plannerDao.insertExam(FirestoreSyncManager.mapToExam(data, id, local?.id))
        }
        restore("planner_tasks") { id, data ->
            val local = plannerDao.getPlannerTaskByFirestoreId(id)
            plannerDao.insertPlannerTask(FirestoreSyncManager.mapToPlannerTask(data, id, local?.id))
        }
        restore("schedule_overrides") { id, data ->
            val local = plannerDao.getScheduleOverrideByFirestoreId(id)
            plannerDao.insertOverride(FirestoreSyncManager.mapToScheduleOverride(data, id, local?.id))
        }
    }

    // Timetable API
    fun getTimetable(courseCode: String): Flow<List<TimetableClass>> =
        plannerDao.getTimetableForCourse(courseCode)

    suspend fun addClass(classItem: TimetableClass) {
        plannerDao.insertClass(classItem)
        syncManager.pushTimetableClass(classItem)
    }

    suspend fun deleteClass(id: Int) {
        val firestoreId = plannerDao.getTimetableClassById(id)?.firestoreId
        plannerDao.deleteClassById(id)
        if (firestoreId != null) {
            syncManager.deleteTimetableClass(firestoreId)
        }
    }

    suspend fun clearTimetable(courseCode: String) {
        val items = plannerDao.getAllTimetableClassesOnce().filter { it.courseCode == courseCode }
        plannerDao.clearTimetableForCourse(courseCode)
        items.forEach {
            syncManager.deleteTimetableClass(it.firestoreId)
        }
    }

    // Assignments API
    fun getAssignments(courseCode: String): Flow<List<Assignment>> =
        plannerDao.getAssignmentsForCourse(courseCode)

    suspend fun addAssignment(assignment: Assignment): Long {
        val id = plannerDao.insertAssignment(assignment)
        syncManager.pushAssignment(assignment)
        return id
    }

    suspend fun deleteAssignment(id: Int) {
        val firestoreId = plannerDao.getAssignmentById(id)?.firestoreId
        plannerDao.deleteAssignmentById(id)
        if (firestoreId != null) {
            syncManager.deleteAssignment(firestoreId)
        }
    }

    suspend fun updateAssignmentStatus(id: Int, completed: Boolean) {
        val status = if (completed) "Completed" else "Pending"
        plannerDao.updateAssignmentStatus(id, status)
        plannerDao.getAssignmentById(id)?.let {
            syncManager.pushAssignment(it)
        }
    }

    // Assessments API
    fun getAssessments(courseCode: String): Flow<List<Assessment>> =
        plannerDao.getAssessmentsForCourse(courseCode)

    suspend fun addAssessment(assessment: Assessment): Long {
        val id = plannerDao.insertAssessment(assessment)
        syncManager.pushAssessment(assessment)
        return id
    }

    suspend fun addAssignmentLocally(assignment: Assignment): Long {
        return plannerDao.insertAssignment(assignment)
    }

    suspend fun addAssessmentLocally(assessment: Assessment): Long {
        return plannerDao.insertAssessment(assessment)
    }

    suspend fun getAssignmentByFirestoreId(firestoreId: String): Assignment? {
        return plannerDao.getAssignmentByFirestoreId(firestoreId)
    }

    suspend fun getAssessmentByFirestoreId(firestoreId: String): Assessment? {
        return plannerDao.getAssessmentByFirestoreId(firestoreId)
    }

    suspend fun getAssignmentById(id: Int): Assignment? {
        return plannerDao.getAssignmentById(id)
    }

    suspend fun getAssessmentById(id: Int): Assessment? {
        return plannerDao.getAssessmentById(id)
    }

    suspend fun getAllAssignmentsOnce(): List<Assignment> {
        return plannerDao.getAllAssignmentsOnce()
    }

    suspend fun getAllAssessmentsOnce(): List<Assessment> {
        return plannerDao.getAllAssessmentsOnce()
    }

    suspend fun findMatchingAssignment(courseCode: String, subject: String, title: String, dueDate: Long): Assignment? {
        return plannerDao.getAllAssignmentsOnce().find {
            it.courseCode.equals(courseCode, ignoreCase = true) &&
            it.subject.equals(subject, ignoreCase = true) &&
            it.title.equals(title, ignoreCase = true) &&
            kotlin.math.abs(it.dueDate - dueDate) < 120000L
        }
    }

    suspend fun findMatchingAssessment(courseCode: String, subject: String, title: String, date: Long): Assessment? {
        return plannerDao.getAllAssessmentsOnce().find {
            it.courseCode.equals(courseCode, ignoreCase = true) &&
            it.subject.equals(subject, ignoreCase = true) &&
            it.title.equals(title, ignoreCase = true) &&
            kotlin.math.abs(it.date - date) < 120000L
        }
    }

    suspend fun deleteAssessment(id: Int) {
        val firestoreId = plannerDao.getAssessmentById(id)?.firestoreId
        plannerDao.deleteAssessmentById(id)
        if (firestoreId != null) {
            syncManager.deleteAssessment(firestoreId)
        }
    }

    suspend fun updateAssessmentStatus(id: Int, completed: Boolean) {
        val status = if (completed) "Completed" else "Upcoming"
        plannerDao.updateAssessmentStatus(id, status)
        plannerDao.getAssessmentById(id)?.let {
            syncManager.pushAssessment(it)
        }
    }

    // Study Tasks API
    fun getStudyTasks(courseCode: String): Flow<List<StudyTask>> =
        plannerDao.getStudyTasksForCourse(courseCode)

    suspend fun addStudyTask(task: StudyTask): Long {
        val id = plannerDao.insertStudyTask(task)
        syncManager.pushStudyTask(task)
        return id
    }

    suspend fun deleteStudyTask(id: Int) {
        val firestoreId = plannerDao.getStudyTaskById(id)?.firestoreId
        plannerDao.deleteStudyTaskById(id)
        if (firestoreId != null) {
            syncManager.deleteStudyTask(firestoreId)
        }
    }

    suspend fun updateStudyTaskProgress(id: Int, progress: Int) {
        plannerDao.updateStudyTaskProgress(id, progress)
        plannerDao.getStudyTaskById(id)?.let {
            syncManager.pushStudyTask(it)
        }
    }

    // Chat History API
    fun getChatMessages(): Flow<List<ChatMessage>> = plannerDao.getChatMessages()
    suspend fun addChatMessage(message: ChatMessage) = plannerDao.insertChatMessage(message)
    suspend fun clearChat() = plannerDao.clearChatHistory()

    // Notifications API
    fun getNotifications(): Flow<List<InAppNotification>> = plannerDao.getNotifications()
    suspend fun addNotification(notification: InAppNotification) =
        plannerDao.insertNotification(notification)
    suspend fun markNotificationRead(id: Int) = plannerDao.markNotificationAsRead(id)
    suspend fun clearAllNotifications() = plannerDao.clearNotifications()

    // Exams API
    fun getExams(courseCode: String): Flow<List<Exam>> = plannerDao.getExamsForCourse(courseCode)
    suspend fun addExam(exam: Exam) {
        plannerDao.insertExam(exam)
        syncManager.pushExam(exam)
    }

    suspend fun deleteExam(id: Int) {
        val firestoreId = plannerDao.getExamById(id)?.firestoreId
        plannerDao.deleteExamById(id)
        if (firestoreId != null) {
            syncManager.deleteExam(firestoreId)
        }
    }

    suspend fun clearExams(courseCode: String) {
        val items = plannerDao.getAllExamsOnce().filter { it.courseCode == courseCode }
        plannerDao.clearExamsForCourse(courseCode)
        items.forEach {
            syncManager.deleteExam(it.firestoreId)
        }
    }

    // Teachers API
    fun getTeachers(): Flow<List<Teacher>> = plannerDao.getAllTeachers()
    suspend fun addTeacher(teacher: Teacher) = plannerDao.insertTeacher(teacher)
    suspend fun deleteTeacher(name: String) = plannerDao.deleteTeacher(name)

    // Rooms API
    fun getRooms(): Flow<List<RoomEntity>> = plannerDao.getAllRooms()
    suspend fun addRoom(room: RoomEntity) = plannerDao.insertRoom(room)
    suspend fun deleteRoom(roomName: String) = plannerDao.deleteRoom(roomName)

    // Planner Tasks API
    fun getPlannerTasks(courseCode: String): Flow<List<PlannerTask>> = plannerDao.getPlannerTasksForCourse(courseCode)
    suspend fun addPlannerTask(task: PlannerTask) {
        plannerDao.insertPlannerTask(task)
        syncManager.pushPlannerTask(task)
    }

    suspend fun updatePlannerTaskStatus(id: Int, isCompleted: Boolean) {
        plannerDao.updatePlannerTaskStatus(id, if (isCompleted) 1 else 0)
        plannerDao.getPlannerTaskById(id)?.let {
            syncManager.pushPlannerTask(it)
        }
    }

    suspend fun deletePlannerTask(id: Int) {
        val firestoreId = plannerDao.getPlannerTaskById(id)?.firestoreId
        plannerDao.deletePlannerTaskById(id)
        if (firestoreId != null) {
            syncManager.deletePlannerTask(firestoreId)
        }
    }

    // Overrides API
    fun getOverrides(courseCode: String): Flow<List<ScheduleOverride>> = plannerDao.getOverridesForCourse(courseCode)
    suspend fun addOverride(override: ScheduleOverride) {
        plannerDao.insertOverride(override)
        syncManager.pushScheduleOverride(override)
    }

    suspend fun deleteOverride(id: Int) {
        val firestoreId = plannerDao.getScheduleOverrideById(id)?.firestoreId
        plannerDao.deleteOverrideById(id)
        if (firestoreId != null) {
            syncManager.deleteScheduleOverride(firestoreId)
        }
    }

    suspend fun clearOverrides(courseCode: String) {
        val items = plannerDao.getAllScheduleOverridesOnce().filter { it.courseCode == courseCode }
        plannerDao.clearOverridesForCourse(courseCode)
        items.forEach {
            syncManager.deleteScheduleOverride(it.firestoreId)
        }
    }

    // User Profile API
    fun getUserProfile(uid: String): Flow<UserProfile?> = plannerDao.getUserProfile(uid)
    suspend fun getUserProfileOnce(uid: String): UserProfile? = plannerDao.getUserProfileOnce(uid)
    suspend fun saveUserProfile(profile: UserProfile) = plannerDao.insertUserProfile(profile)
    suspend fun clearUserProfile() = plannerDao.clearUserProfiles()

    // Attendance Records API
    fun getAttendanceForDate(dateString: String): Flow<List<AttendanceRecord>> = plannerDao.getAttendanceForDate(dateString)
    fun getAllAttendance(): Flow<List<AttendanceRecord>> = plannerDao.getAllAttendance()

    suspend fun saveAttendanceRecord(record: AttendanceRecord) {
        val existing = if (record.firestoreId.isNotBlank()) {
            plannerDao.getAttendanceRecordByFirestoreId(record.firestoreId)
        } else null ?: if (record.id != 0) {
            plannerDao.getAttendanceRecordById(record.id)
        } else {
            plannerDao.getAllAttendanceRecordsOnce().firstOrNull {
                it.dateString == record.dateString &&
                it.subject.equals(record.subject, ignoreCase = true) &&
                ((!record.startTime.isNullOrBlank() && it.startTime == record.startTime) ||
                 (!record.classTime.isNullOrBlank() && it.classTime == record.classTime))
            }
        }
        val finalRecord = if (existing != null) {
            record.copy(
                id = existing.id,
                firestoreId = if (record.firestoreId.isNotBlank()) record.firestoreId else existing.firestoreId
            )
        } else {
            record
        }
        plannerDao.insertAttendanceRecord(finalRecord)
        syncManager.pushAttendanceRecord(finalRecord)
    }

    suspend fun saveAttendanceRecords(records: List<AttendanceRecord>) {
        records.forEach { saveAttendanceRecord(it) }
    }

    suspend fun deleteAttendanceForDate(dateString: String) {
        val records = plannerDao.getAllAttendanceRecordsOnce().filter { it.dateString == dateString }
        plannerDao.deleteAttendanceForDate(dateString)
        records.forEach {
            syncManager.deleteAttendanceRecord(it.firestoreId)
        }
    }

    suspend fun deleteAttendanceRecord(record: AttendanceRecord) {
        plannerDao.deleteAttendanceRecordById(record.id)
        syncManager.deleteAttendanceRecord(record.firestoreId)
    }

    suspend fun clearAllAttendance() {
        plannerDao.clearAllAttendance()
    }

    // Daily Subject Revisions API
    fun getRevisionsForDate(dateString: String): Flow<List<DailySubjectRevision>> = plannerDao.getRevisionsForDate(dateString)
    fun getAllRevisions(): Flow<List<DailySubjectRevision>> = plannerDao.getAllRevisions()
    suspend fun getRevisionForClass(dateString: String, subject: String, periodNumber: Int, classTime: String): DailySubjectRevision? =
        plannerDao.getRevisionForClass(dateString, subject, periodNumber, classTime)
    suspend fun saveRevision(revision: DailySubjectRevision) = plannerDao.insertRevision(revision)
    suspend fun deleteRevision(id: Int) = plannerDao.deleteRevisionById(id)


    // Clean timetable initialization - does not force dummy classes into user database
    suspend fun populateDefaultTimetableIfEmpty(courseCode: String) = timetableMutex.withLock {
        // Never overwrite or auto-inject fake dummy classes into the student's database.
        // The timetable strictly retains what the user actually scans, uploads, or creates.
    }

    private fun createDefaultClassesForCourse(courseCode: String): List<TimetableClass> {
        val classes = mutableListOf<TimetableClass>()
        
        if (courseCode == "BHMS") {
            // Govt. Homoeopathic Medical College, Thiruvananthapuram, I BHMS 2025 Batch (Effective From: 15 July 2026)
            class TempClass(val subject: String, val start: String, val end: String, val period: Int)
            val daySchedules = mapOf(
                1 to listOf(
                    TempClass("Repertory / Materia Medica / Yoga", "08:30 AM", "09:30 AM", 1),
                    TempClass("Anatomy", "09:30 AM", "10:30 AM", 2),
                    TempClass("Physiology (Non-Lecture)", "10:30 AM", "01:00 PM", 3),
                    TempClass("Lunch Break", "01:00 PM", "01:30 PM", 0),
                    TempClass("Physiology", "01:30 PM", "02:30 PM", 4),
                    TempClass("Anatomy", "02:30 PM", "03:30 PM", 5)
                ),
                2 to listOf(
                    TempClass("Physiology", "08:30 AM", "09:30 AM", 1),
                    TempClass("Pharmacy", "09:30 AM", "10:30 AM", 2),
                    TempClass("Anatomy (Non-Lecture)", "10:30 AM", "01:00 PM", 3),
                    TempClass("Lunch Break", "01:00 PM", "01:30 PM", 0),
                    TempClass("Anatomy", "01:30 PM", "02:30 PM", 4),
                    TempClass("Physiology", "02:30 PM", "03:30 PM", 5)
                ),
                3 to listOf(
                    TempClass("Clinical Posting", "08:00 AM", "10:30 AM", 1),
                    TempClass("Anatomy (Non-Lecture)", "10:30 AM", "01:00 PM", 3),
                    TempClass("Lunch Break", "01:00 PM", "01:30 PM", 0),
                    TempClass("Pharmacy (Non-Lecture)", "01:30 PM", "03:30 PM", 4)
                ),
                4 to listOf(
                    TempClass("Clinical Posting", "08:00 AM", "10:30 AM", 1),
                    TempClass("Physiology (Non-Lecture)", "10:30 AM", "01:00 PM", 3),
                    TempClass("Lunch Break", "01:00 PM", "01:30 PM", 0),
                    TempClass("Anatomy", "01:30 PM", "02:30 PM", 4),
                    TempClass("Physiology", "02:30 PM", "03:30 PM", 5)
                ),
                5 to listOf(
                    TempClass("Organon", "08:30 AM", "09:30 AM", 1),
                    TempClass("Physiology", "09:30 AM", "10:30 AM", 2),
                    TempClass("Physiology (Non-Lecture)", "10:30 AM", "01:00 PM", 3),
                    TempClass("Lunch Break", "01:00 PM", "01:30 PM", 0),
                    TempClass("Anatomy", "01:30 PM", "02:30 PM", 4),
                    TempClass("Pharmacy", "02:30 PM", "03:30 PM", 5)
                ),
                6 to listOf(
                    TempClass("Materia Medica", "08:30 AM", "09:30 AM", 1),
                    TempClass("Organon", "09:30 AM", "10:30 AM", 2),
                    TempClass("Anatomy (Non-Lecture)", "10:30 AM", "01:00 PM", 3),
                    TempClass("Lunch Break", "01:00 PM", "01:30 PM", 0),
                    TempClass("Physiology", "01:30 PM", "02:30 PM", 4),
                    TempClass("Anatomy", "02:30 PM", "03:30 PM", 5)
                )
            )

            for ((day, periods) in daySchedules) {
                periods.forEachIndexed { index, item ->
                    val subject = item.subject
                    val start = item.start
                    val end = item.end
                    val periodNum = item.period
                    val color = when {
                        subject.contains("Materia") -> "#0D9488" // Teal
                        subject.contains("Anatomy (Non-Lecture)") -> "#4F46E5" // Deep indigo
                        subject.contains("Anatomy") -> "#6366F1" // Indigo
                        subject.contains("Physiology (Non-Lecture)") -> "#0369A1" // Dark sky blue
                        subject.contains("Physiology") -> "#0284C7" // Sky blue
                        subject.contains("Organon") -> "#D97706" // Amber
                        subject.contains("Pharmacy (Non-Lecture)") -> "#7C3AED" // Deep purple
                        subject.contains("Pharmacy") -> "#8B5CF6" // Purple
                        subject.contains("Clinical") -> "#EC4899" // Pink / Rose
                        subject.contains("Repertory") || subject.contains("Yoga") -> "#10B981" // Emerald
                        subject.contains("Lunch") -> "#78716C" // Stone (neutral)
                        else -> "#64748B"
                    }
                    val isLab = subject.contains("Non-Lecture") || subject.contains("Yoga") || subject.contains("Break") || subject.contains("Clinical") || subject.contains("Posting")
                    val room = when {
                        subject == "Lunch Break" -> "Cafeteria"
                        subject.contains("Clinical") -> "Clinical Ward / OPD"
                        subject.contains("Anatomy") && isLab -> "Dissection Hall"
                        subject.contains("Physiology") && isLab -> "Physiology Lab"
                        subject.contains("Pharmacy") && isLab -> "Pharmacy Lab"
                        subject.contains("Yoga") -> "Yoga/Recreation Hall"
                        else -> "Lecture Hall (I BHMS)"
                    }
                    val teacher = when {
                        subject.contains("Clinical") -> "Dr. S. Nair"
                        subject.contains("Anatomy") -> "Dr. Sharma"
                        subject.contains("Physiology") -> "Dr. Verma"
                        subject.contains("Materia") -> "Dr. Hahnemann"
                        subject.contains("Organon") -> "Dr. Kent"
                        subject.contains("Pharmacy") -> "Dr. Mehta"
                        subject.contains("Yoga") -> "Yogi Gupta"
                        else -> "N/A"
                    }
                    
                    classes.add(
                        TimetableClass(
                            courseCode = "BHMS",
                            dayOfWeek = day,
                            periodNumber = if (periodNum == 0) index + 1 else periodNum,
                            subject = subject,
                            startTime = start,
                            endTime = end,
                            room = room,
                            teacherName = if (subject == "Lunch Break") null else teacher,
                            colorHex = color
                        )
                    )
                }
            }
            return classes
        }

        // Days 1=Mon, 2=Tue, 3=Wed, 4=Thu, 5=Fri, 6=Sat
        val subjects = when (courseCode) {
            "BHMS" -> listOf(
                "Materia Medica",
                "Organon of Medicine",
                "Homeopathic Pharmacy",
                "Anatomy Lab",
                "Physiology",
                "Pathology"
            )
            "MBBS" -> listOf(
                "Anatomy Lecture",
                "Physiology",
                "Biochemistry",
                "Pathology Lab",
                "Pharmacology",
                "Community Medicine"
            )
            "BDS" -> listOf(
                "Dental Anatomy",
                "Oral Histology",
                "General Anatomy",
                "Physiology & Biochemistry",
                "Dental Materials",
                "Preclinical Prosthodontics"
            )
            "BAMS" -> listOf(
                "Kriya Sharir (Physiology)",
                "Rachana Sharir (Anatomy)",
                "Padartha Vigyan",
                "Sanskrit",
                "Ashtanga Hridaya",
                "Maulika Siddhanta"
            )
            "NURSING" -> listOf(
                "Nursing Foundations",
                "Nutrition & Dietetics",
                "Anatomy & Physiology",
                "Psychology",
                "Microbiology",
                "Clinical Practicum"
            )
            "PHARMACY" -> listOf(
                "Pharmaceutics",
                "Pharmaceutical Chemistry",
                "Pharmacognosy",
                "Human Anatomy & Physiology",
                "Pharmaceutical Analysis",
                "Dispensing Lab"
            )
            else -> listOf("General Medicine", "Clinical Rotation", "Surgical Seminar", "Ward Round")
        }

        // Generate a standard weekly calendar
        val colors = listOf("#4F46E5", "#06B6D4", "#10B981", "#F59E0B", "#EF4444", "#8B5CF6")
        val periods = listOf(
            Triple("09:00 AM", "10:00 AM", 1),
            Triple("10:05 AM", "11:05 AM", 2),
            Triple("11:10 AM", "12:10 PM", 3),
            Triple("01:00 PM", "02:00 PM", 4),
            Triple("02:05 PM", "04:00 PM", 5) // Usually lab or practical
        )

        for (day in 1..7) { // Monday to Sunday (Full 7-day college routine)
            val maxPeriod = when (day) {
                6 -> 3 // Saturday half day
                7 -> 2 // Sunday Clinical / Tutorial Session
                else -> 5 // Regular full college day
            }
            for (pIdx in 0 until maxPeriod) {
                val period = periods[pIdx]
                // Pick subjects cyclically with a shuffle offset depending on the day
                val subIndex = (pIdx + day) % subjects.size
                val subjectName = subjects[subIndex]
                val isLab = subjectName.lowercase().contains("lab") || subjectName.lowercase().contains("clinical") || subjectName.lowercase().contains("practicum")
                
                classes.add(
                    TimetableClass(
                        courseCode = courseCode,
                        dayOfWeek = day,
                        periodNumber = period.third,
                        subject = subjectName,
                        startTime = period.first,
                        endTime = period.second,
                        room = if (isLab) "Clinical Lab 2" else "Lecture Hall ${if (day % 2 == 0) "B" else "A"}",
                        teacherName = "Dr. " + when (subjectName.take(5)) {
                            "Anato" -> "Sharma"
                            "Physi" -> "Verma"
                            "Mater" -> "Hahnemann"
                            "Organ" -> "Kent"
                            "Bioch" -> "Reddy"
                            "Pharm" -> "Mehta"
                            "Patho" -> "Joshi"
                            else -> "Gupta"
                        },
                        colorHex = colors[subIndex % colors.size]
                    )
                )
            }
        }
        return classes
    }

    fun getDefaultParsedTimetableForCourse(courseCode: String): List<com.example.data.model.ParsedTimetableClass> {
        val classes = createDefaultClassesForCourse(courseCode)
        return classes.map { cls ->
            com.example.data.model.ParsedTimetableClass(
                day_of_week = cls.dayOfWeek,
                period_number = cls.periodNumber,
                start_time = cls.startTime,
                end_time = cls.endTime,
                subject = cls.subject,
                teacher_name = cls.teacherName,
                room = cls.room,
                is_practical = cls.subject.contains("Lab", ignoreCase = true) || cls.subject.contains("Practical", ignoreCase = true) || cls.subject.contains("Non-Lecture", ignoreCase = true) || cls.subject.contains("Clinical", ignoreCase = true),
                is_lunch_break = cls.subject.contains("Lunch", ignoreCase = true),
                confidence = "High",
                is_uncertain = false,
                notes = "Pre-loaded course curriculum",
                batch = "All Batches",
                department = cls.subject.split(" ").firstOrNull() ?: "General"
            )
        }
    }

    // Completed Syllabus Topics
    fun getCompletedTopicsForCourse(courseCode: String): Flow<List<CompletedSyllabusTopic>> =
        plannerDao.getCompletedTopicsForCourse(courseCode)

    fun getCompletedTopicsForYear(courseCode: String, academicYear: String): Flow<List<CompletedSyllabusTopic>> =
        plannerDao.getCompletedTopicsForYear(courseCode, academicYear)

    suspend fun addCompletedTopic(topic: CompletedSyllabusTopic): Long {
        val existing = (if (topic.firestoreId.isNotBlank()) plannerDao.getCompletedTopicByFirestoreId(topic.firestoreId) else null)
            ?: findMatchingSimilarCompletedTopic(topic.courseCode, topic.subject, topic.topicTitle)
        if (existing != null) {
            val updated = existing.copy(
                firestoreId = if (existing.firestoreId.isBlank() && topic.firestoreId.isNotBlank()) topic.firestoreId else existing.firestoreId,
                authorName = if ((existing.authorName.isBlank() || existing.authorName == "Classmate") && topic.authorName.isNotBlank() && topic.authorName != "Classmate") topic.authorName else existing.authorName,
                authorUid = if (existing.authorUid.isBlank() && topic.authorUid.isNotBlank()) topic.authorUid else existing.authorUid,
                teacherName = existing.teacherName ?: topic.teacherName,
                notes = existing.notes ?: topic.notes
            )
            plannerDao.updateCompletedTopic(updated)
            syncManager.pushCompletedTopic(updated)
            return existing.id.toLong()
        }
        val id = plannerDao.insertCompletedTopic(topic)
        syncManager.pushCompletedTopic(topic.copy(id = id.toInt()))
        return id
    }

    suspend fun updateCompletedTopic(topic: CompletedSyllabusTopic) {
        plannerDao.updateCompletedTopic(topic)
        syncManager.pushCompletedTopic(topic)
    }

    suspend fun deleteCompletedTopic(id: Int) {
        val firestoreId = plannerDao.getCompletedTopicById(id)?.firestoreId
        plannerDao.deleteCompletedTopicById(id)
        if (firestoreId != null) {
            syncManager.deleteCompletedTopic(firestoreId)
        }
    }

    suspend fun getCompletedTopicById(id: Int): CompletedSyllabusTopic? {
        return plannerDao.getCompletedTopicById(id)
    }

    suspend fun addCompletedTopicLocally(topic: CompletedSyllabusTopic): Long {
        val existing = (if (topic.firestoreId.isNotBlank()) plannerDao.getCompletedTopicByFirestoreId(topic.firestoreId) else null)
            ?: findMatchingSimilarCompletedTopic(topic.courseCode, topic.subject, topic.topicTitle)
        if (existing != null) {
            val updated = existing.copy(
                firestoreId = if (existing.firestoreId.isBlank() && topic.firestoreId.isNotBlank()) topic.firestoreId else existing.firestoreId,
                authorName = if ((existing.authorName.isBlank() || existing.authorName == "Classmate") && topic.authorName.isNotBlank() && topic.authorName != "Classmate") topic.authorName else existing.authorName,
                authorUid = if (existing.authorUid.isBlank() && topic.authorUid.isNotBlank()) topic.authorUid else existing.authorUid,
                teacherName = existing.teacherName ?: topic.teacherName,
                notes = existing.notes ?: topic.notes
            )
            plannerDao.updateCompletedTopic(updated)
            return existing.id.toLong()
        }
        return plannerDao.insertCompletedTopic(topic)
    }

    suspend fun addClassLocally(classItem: TimetableClass) {
        val existing = if (classItem.firestoreId.isNotBlank()) {
            plannerDao.getTimetableClassByFirestoreId(classItem.firestoreId)
        } else {
            null
        } ?: if (classItem.periodNumber > 0) {
            plannerDao.findMatchingTimetableClassByPeriod(classItem.courseCode, classItem.dayOfWeek, classItem.periodNumber)
        } else {
            null
        } ?: if (classItem.startTime.isNotBlank()) {
            plannerDao.findMatchingTimetableClassByTime(classItem.courseCode, classItem.dayOfWeek, classItem.subject, classItem.startTime)
        } else {
            null
        }

        val itemToInsert = if (existing != null) {
            classItem.copy(id = existing.id)
        } else {
            classItem
        }
        plannerDao.insertClass(itemToInsert)
    }

    suspend fun getTimetableClassByFirestoreId(firestoreId: String): TimetableClass? {
        return plannerDao.getTimetableClassByFirestoreId(firestoreId)
    }

    suspend fun getCompletedTopicByFirestoreId(firestoreId: String): CompletedSyllabusTopic? {
        return plannerDao.getCompletedTopicByFirestoreId(firestoreId)
    }

    suspend fun deleteCompletedTopicByFirestoreId(firestoreId: String) {
        plannerDao.deleteCompletedTopicByFirestoreId(firestoreId)
    }

    suspend fun deleteTimetableClassByFirestoreId(firestoreId: String) {
        val cls = plannerDao.getTimetableClassByFirestoreId(firestoreId)
        if (cls != null) {
            plannerDao.deleteClassById(cls.id)
        }
    }

    suspend fun findMatchingCompletedTopic(courseCode: String, subject: String, topicTitle: String): CompletedSyllabusTopic? {
        return findMatchingSimilarCompletedTopic(courseCode, subject, topicTitle)
    }

    suspend fun findMatchingSimilarCompletedTopic(courseCode: String, subject: String, topicTitle: String): CompletedSyllabusTopic? {
        val all = plannerDao.getAllCompletedTopicsOnce()
        val sTrim = subject.trim()
        val tTrim = topicTitle.trim()

        // 1. Exact match by subject and title
        val exact = all.firstOrNull {
            it.subject.trim().equals(sTrim, ignoreCase = true) &&
            it.topicTitle.trim().equals(tTrim, ignoreCase = true)
        }
        if (exact != null) return exact

        // 2. Similar title strictly in same/similar subject
        return all.firstOrNull {
            com.example.util.ChapterSimilarityHelper.isSameOrSimilarSubject(it.subject, sTrim) &&
            com.example.util.ChapterSimilarityHelper.isSimilar(it.topicTitle, tTrim, it.subject, sTrim)
        }
    }

    suspend fun findMatchingSimilarAssignment(courseCode: String, subject: String, title: String): Assignment? {
        val all = plannerDao.getAllAssignmentsOnce()
        val sTrim = subject.trim()
        val tTrim = title.trim()

        val exact = all.firstOrNull {
            it.subject.trim().equals(sTrim, ignoreCase = true) &&
            it.title.trim().equals(tTrim, ignoreCase = true)
        }
        if (exact != null) return exact

        return all.firstOrNull {
            com.example.util.ChapterSimilarityHelper.isSameOrSimilarSubject(it.subject, sTrim) &&
            com.example.util.ChapterSimilarityHelper.isSimilar(it.title, tTrim, it.subject, sTrim)
        }
    }

    suspend fun findMatchingSimilarAssessment(courseCode: String, subject: String, title: String): Assessment? {
        val all = plannerDao.getAllAssessmentsOnce()
        val sTrim = subject.trim()
        val tTrim = title.trim()

        val exact = all.firstOrNull {
            it.subject.trim().equals(sTrim, ignoreCase = true) &&
            it.title.trim().equals(tTrim, ignoreCase = true)
        }
        if (exact != null) return exact

        return all.firstOrNull {
            com.example.util.ChapterSimilarityHelper.isSameOrSimilarSubject(it.subject, sTrim) &&
            com.example.util.ChapterSimilarityHelper.isSimilar(it.title, tTrim, it.subject, sTrim)
        }
    }

    suspend fun deduplicateCompletedTopics() {
        val all = plannerDao.getAllCompletedTopicsOnce()
        if (all.size <= 1) return

        val uniqueTopics = mutableListOf<CompletedSyllabusTopic>()
        val toDeleteIds = mutableSetOf<Int>()

        for (topic in all) {
            val match = uniqueTopics.firstOrNull { existing ->
                (existing.firestoreId.isNotBlank() && existing.firestoreId == topic.firestoreId) ||
                (com.example.util.ChapterSimilarityHelper.isSameOrSimilarSubject(existing.subject, topic.subject) &&
                 (existing.topicTitle.trim().equals(topic.topicTitle.trim(), ignoreCase = true) ||
                  com.example.util.ChapterSimilarityHelper.isSimilar(existing.topicTitle, topic.topicTitle, existing.subject, topic.subject)))
            }

            if (match == null) {
                uniqueTopics.add(topic)
            } else {
                // If the new duplicate has a better/non-blank author name, update the retained one
                if ((match.authorName.isBlank() || match.authorName == "Classmate") &&
                    topic.authorName.isNotBlank() && topic.authorName != "Classmate") {
                    val updated = match.copy(
                        authorName = topic.authorName,
                        authorUid = topic.authorUid,
                        teacherName = match.teacherName ?: topic.teacherName,
                        notes = match.notes ?: topic.notes
                    )
                    plannerDao.updateCompletedTopic(updated)
                    uniqueTopics.remove(match)
                    uniqueTopics.add(updated)
                }
                toDeleteIds.add(topic.id)
            }
        }

        for (id in toDeleteIds) {
            plannerDao.deleteCompletedTopicById(id)
        }
        if (toDeleteIds.isNotEmpty()) {
        }
    }

    suspend fun deduplicateAssignments() {
        val all = plannerDao.getAllAssignmentsOnce()
        if (all.size <= 1) return

        val unique = mutableListOf<Assignment>()
        val toDeleteIds = mutableSetOf<Int>()

        for (asg in all) {
            val match = unique.firstOrNull { existing ->
                (existing.firestoreId.isNotBlank() && existing.firestoreId == asg.firestoreId) ||
                (existing.subject.trim().equals(asg.subject.trim(), ignoreCase = true) &&
                 existing.title.trim().equals(asg.title.trim(), ignoreCase = true))
            }
            if (match == null) {
                unique.add(asg)
            } else {
                if ((match.authorName.isBlank() || match.authorName == "Classmate") &&
                    asg.authorName.isNotBlank() && asg.authorName != "Classmate") {
                    val updated = match.copy(authorName = asg.authorName, authorUid = asg.authorUid)
                    plannerDao.insertAssignment(updated)
                }
                toDeleteIds.add(asg.id)
            }
        }

        for (id in toDeleteIds) {
            plannerDao.deleteAssignmentById(id)
        }
    }

    suspend fun deduplicateAssessments() {
        val all = plannerDao.getAllAssessmentsOnce()
        if (all.size <= 1) return

        val unique = mutableListOf<Assessment>()
        val toDeleteIds = mutableSetOf<Int>()

        for (ass in all) {
            val match = unique.firstOrNull { existing ->
                (existing.firestoreId.isNotBlank() && existing.firestoreId == ass.firestoreId) ||
                (existing.subject.trim().equals(ass.subject.trim(), ignoreCase = true) &&
                 existing.title.trim().equals(ass.title.trim(), ignoreCase = true))
            }
            if (match == null) {
                unique.add(ass)
            } else {
                if ((match.authorName.isBlank() || match.authorName == "Classmate") &&
                    ass.authorName.isNotBlank() && ass.authorName != "Classmate") {
                    val updated = match.copy(authorName = ass.authorName, authorUid = ass.authorUid)
                    plannerDao.insertAssessment(updated)
                }
                toDeleteIds.add(ass.id)
            }
        }

        for (id in toDeleteIds) {
            plannerDao.deleteAssessmentById(id)
        }
    }

    suspend fun deduplicateTimetableClasses() {
        val all = plannerDao.getAllTimetableClassesOnce()
        if (all.isEmpty()) return

        val toDeleteIds = mutableSetOf<Int>()
        val unique = mutableListOf<TimetableClass>()

        for (cls in all) {
            val sub = cls.subject.trim().lowercase()
            // Clean noise lines like "Note: Clinical postings will be from..."
            if (sub.startsWith("note:") || sub.startsWith("notice:") || sub.contains("postings will be from") || sub.contains("classes will be from") || sub.length < 2) {
                toDeleteIds.add(cls.id)
                continue
            }

            val dup = unique.firstOrNull { u ->
                u.courseCode.equals(cls.courseCode, ignoreCase = true) &&
                u.dayOfWeek == cls.dayOfWeek && (
                    (u.firestoreId.isNotBlank() && u.firestoreId == cls.firestoreId) ||
                    (u.periodNumber > 0 && u.periodNumber == cls.periodNumber) ||
                    (u.startTime.isNotBlank() && u.startTime.equals(cls.startTime, ignoreCase = true) && u.endTime.equals(cls.endTime, ignoreCase = true)) ||
                    (u.startTime.isNotBlank() && u.startTime.equals(cls.startTime, ignoreCase = true) && u.subject.trim().equals(cls.subject.trim(), ignoreCase = true))
                )
            }

            if (dup == null) {
                unique.add(cls)
            } else {
                // If the new one has author attribution and the kept one does not, update the retained one
                if ((dup.authorName.isBlank() || dup.authorName == "Classmate") && cls.authorName.isNotBlank() && cls.authorName != "Classmate") {
                    val updated = dup.copy(authorName = cls.authorName, authorUid = cls.authorUid, firestoreId = cls.firestoreId)
                    plannerDao.insertClass(updated)
                }
                toDeleteIds.add(cls.id)
            }
        }

        for (id in toDeleteIds) {
            plannerDao.deleteClassById(id)
        }
        if (toDeleteIds.isNotEmpty()) {
        }
    }

    suspend fun findMatchingAssignmentExact(courseCode: String, subject: String, title: String): Assignment? {
        return plannerDao.findMatchingAssignmentExact(courseCode, subject, title)
    }

    suspend fun findMatchingAssessmentExact(courseCode: String, subject: String, title: String): Assessment? {
        return plannerDao.findMatchingAssessmentExact(courseCode, subject, title)
    }

    suspend fun findMatchingTimetableClass(courseCode: String, dayOfWeek: Int, periodNumber: Int): TimetableClass? {
        return plannerDao.findMatchingTimetableClassByPeriod(courseCode, dayOfWeek, periodNumber)
    }

    suspend fun getTimetableClassById(id: Int): TimetableClass? {
        return plannerDao.getTimetableClassById(id)
    }

    suspend fun getAllTimetableClassesOnce(): List<TimetableClass> {
        return plannerDao.getAllTimetableClassesOnce()
    }
}

