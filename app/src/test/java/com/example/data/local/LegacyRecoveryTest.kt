package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.room.withTransaction
import com.example.data.model.Assignment
import com.example.data.model.UserProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LegacyRecoveryTest {
    @Test fun onlyOwnerAndMissingRowsAreRestored() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "legacy-test-${System.nanoTime()}"
        val sourceRoom = Room.databaseBuilder(context, PlannerDatabase::class.java, name).allowMainThreadQueries().build()
        val target = Room.inMemoryDatabaseBuilder(context, PlannerDatabase::class.java).allowMainThreadQueries().build()
        try {
            val legacyDao = sourceRoom.plannerDao()
            legacyDao.insertUserProfile(UserProfile(uid="owner",fullName="Test",college="C",course="BHMS",year="1",admissionYear=2025,currentYear="1",semester="1",batch="A"))
            val a=Assignment(courseCode="BHMS",subject="Anatomy",title="Original",dueDate=123L,priority="Medium",status="Pending",type="Assignment",notes="",firestoreId="stable-1")
            val b=a.copy(title="Missing",firestoreId="stable-2")
            legacyDao.insertAssignment(a); legacyDao.insertAssignment(b)
            sourceRoom.close()
            target.plannerDao().insertAssignment(a.copy(title="Newer edit"))
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READONLY).use { source ->
                try {
                    target.withTransaction { LegacyRecovery.merge(source,target.openHelper.writableDatabase,"someone-else"){true} }
                    fail("Wrong owner must fail")
                } catch (_: IllegalArgumentException) {}
                assertEquals(1,target.plannerDao().getAllAssignmentsOnce().size)
                val result=target.withTransaction { LegacyRecovery.merge(source,target.openHelper.writableDatabase,"owner"){true} }
                assertEquals(1,result.inserted)
                assertEquals(1,result.conflicts)
                assertEquals("Newer edit",target.plannerDao().getAssignmentByFirestoreId("stable-1")?.title)
                assertEquals(2,target.plannerDao().getAllAssignmentsOnce().size)
                val repeated=target.withTransaction { LegacyRecovery.merge(source,target.openHelper.writableDatabase,"owner"){true} }
                assertEquals(0,repeated.inserted)
                assertEquals(2,target.plannerDao().getAllAssignmentsOnce().size)
            }
        } finally { sourceRoom.close(); target.close(); context.deleteDatabase(name) }
    }
}
