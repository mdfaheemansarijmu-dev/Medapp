import {before, after, test} from 'node:test'
import {readFileSync} from 'node:fs'
import {initializeTestEnvironment, assertSucceeds, assertFails} from '@firebase/rules-unit-testing'
import {doc, getDoc, setDoc, deleteDoc, getDocs, collection, serverTimestamp, Timestamp} from 'firebase/firestore'
let env
const user = (uid, provider='password') => env.authenticatedContext(uid, {firebase:{sign_in_provider:provider}}).firestore()
const invite='A_0123456789012345678901234567890'
const expired='EXPIRED_012345678901234567890123'
const membership=(db,batch,uid)=>doc(db,'batch_memberships/'+batch+'/members/'+uid)
const join=(code=invite,role='student')=>({role,joinCode:code,joinedAt:serverTimestamp()})
const fixture=(kind,id,uid,batch='A')=>{
  const common={batchKey:batch,authorName:'Test classmate',authorUid:uid,timestamp:Date.now()}
  switch(kind){
    case 'notices':return {...common,id,title:'Notice',message:'Tomorrow',category:'class',urgent:false}
    case 'assignments':return {...common,creatorUid:uid,firestoreId:id,courseCode:'BHMS',subject:'Anatomy',title:'Assignment',dueDate:Date.now(),priority:'Normal',status:'Pending',type:'Assignment',notes:''}
    case 'assessments':return {...common,creatorUid:uid,firestoreId:id,courseCode:'BHMS',subject:'Anatomy',title:'Exam',date:Date.now(),type:'Exam',status:'Upcoming',syllabus:''}
    case 'completed_chapters':return {...common,firestoreId:id,courseCode:'BHMS',academicYear:'1st Year',subject:'Anatomy',topicTitle:'Muscles',completionDate:Date.now(),teacherName:'',notes:''}
    case 'timetable':return {...common,firestoreId:id,courseCode:'BHMS',dayOfWeek:1,periodNumber:1,subject:'Anatomy',startTime:'09:00',endTime:'10:00',room:'',teacherName:'',colorHex:'#4F46E5'}
  }
}
const shared=(db,kind,id,batch='A')=>doc(db,'shared_batches/'+batch+'/'+kind+'/'+id)
before(async () => {
  env = await initializeTestEnvironment({projectId:'demo-medpulse',firestore:{rules:readFileSync('firestore.rules','utf8')}})
  await env.withSecurityRulesDisabled(async ctx => {
    const db=ctx.firestore()
    for (const role of ['student','representative','admin']) await setDoc(membership(db,'A',role),{role})
    await setDoc(membership(db,'B','other-batch'),{role:'student'})
    await setDoc(doc(db,'batch_invites/A/codes/'+invite),{active:true,validUntil:Timestamp.fromMillis(Date.now()+86400000)})
    await setDoc(doc(db,'batch_invites/A/codes/'+expired),{active:true,validUntil:Timestamp.fromMillis(Date.now()-86400000)})
  })
})
after(async () => env?.cleanup())
test('outsiders cannot read or share; personal data owner only',async () => {
  for(const db of [env.unauthenticatedContext().firestore(),user('outsider'),user('admin','anonymous'),user('unjoined','anonymous')]){
    await assertFails(getDoc(shared(db,'notices','1')))
    await assertFails(setDoc(shared(db,'notices','1'),fixture('notices','1','outsider')))
  }
  const db=user('student')
  await assertFails(setDoc(membership(db,'A','student'),{role:'admin'}))
  await assertSucceeds(setDoc(doc(db,'users/student/profile/info'),{name:'Test'}))
  await assertFails(getDoc(doc(db,'users/other/profile/info')))
  await assertFails(setDoc(doc(db,'users/other'),{}))
  await assertFails(setDoc(doc(db,'ai_usage/student'),{count:0}))
})
test('guest may join only via valid batch-specific invitation',async()=>{
  const db=user('guest','anonymous')
  await assertFails(getDoc(doc(db,'batch_invites/A/codes/'+invite)))
  await assertFails(setDoc(membership(db,'A','guest'),join(expired)))
  await assertFails(setDoc(membership(db,'B','guest'),join()))
  await assertFails(setDoc(membership(db,'A','someone-else'),join()))
  await assertFails(setDoc(membership(db,'A','guest'),join(invite,'admin')))
  await assertSucceeds(setDoc(membership(db,'A','guest'),join()))
  await assertSucceeds(getDoc(membership(db,'A','guest')))
  await assertFails(setDoc(membership(db,'A','guest'),join(invite,'admin')))
  await assertFails(setDoc(doc(db,'users/guest/profile/info'),{name:'Private'}))
  await assertFails(getDoc(shared(db,'notices','1','B')))
})
test('enrolled students can publish; peers may edit assignments and assessments only; personal status excluded',async()=>{
  const guest=user('guest','anonymous'), student=user('student'), rep=user('representative')
  for(const kind of ['notices','assignments','assessments','completed_chapters','timetable']){
    const id='guest-'+kind
    const item=fixture(kind,id,'guest')
    await assertSucceeds(getDocs(collection(guest,'shared_batches/A/'+kind)))
    await assertSucceeds(setDoc(shared(guest,kind,id),item))
    await assertSucceeds(getDoc(shared(student,kind,id)))
    await assertFails(deleteDoc(shared(student,kind,id)))
    if (['assignments','assessments'].includes(kind)) {
      await assertSucceeds(setDoc(shared(student,kind,id),{...fixture(kind,id,'student'),creatorUid:'guest',title:'Corrected by classmate'}))
      const updated = (await assertSucceeds(getDoc(shared(guest,kind,id)))).data()
      if (updated.authorUid !== 'student' || updated.creatorUid !== 'guest' || updated.title !== 'Corrected by classmate') throw new Error('Wrong editor attribution')
      await assertFails(deleteDoc(shared(student,kind,id)))
      await assertFails(setDoc(shared(student,kind,id),fixture(kind,id,'student')))
      await assertFails(setDoc(shared(guest,kind,id),{...fixture(kind,id,'student'),creatorUid:'guest'}))
      await assertFails(setDoc(shared(user('outsider'),kind,id),fixture(kind,id,'outsider')))
      await assertFails(setDoc(shared(user('other-batch'),kind,id),fixture(kind,id,'other-batch')))
      await assertSucceeds(setDoc(shared(guest,kind,id),item))
    } else await assertFails(setDoc(shared(student,kind,id),fixture(kind,id,'student')))
    await assertFails(setDoc(shared(guest,kind,id),{...item,privateStudyGoal:'secret'}))
    await assertFails(setDoc(shared(guest,kind,id),{...item,authorUid:'student'}))
    await assertSucceeds(setDoc(shared(guest,kind,id),{...item,timestamp:Date.now()+1}))
    await assertSucceeds(setDoc(shared(rep,kind,id),['assignments','assessments'].includes(kind) ? {...fixture(kind,id,'representative'),creatorUid:'guest'} : fixture(kind,id,'representative')))
    await assertSucceeds(deleteDoc(shared(rep,kind,id)))
    const id2='student-'+kind
    await assertSucceeds(setDoc(shared(student,kind,id2),fixture(kind,id2,'student')))
    await assertSucceeds(deleteDoc(shared(student,kind,id2)))
  }
  await assertFails(setDoc(shared(guest,'assignments','completed'),{...fixture('assignments','completed','guest'),status:'Completed'}))
  await assertFails(setDoc(shared(guest,'unknown','1'),{}))
})

test('legacy collaborative record migrates creator on first edit without granting peer deletion',async()=>{
  const legacy={...fixture('assignments','legacy','guest')};delete legacy.creatorUid
  await env.withSecurityRulesDisabled(async ctx=>setDoc(shared(ctx.firestore(),'assignments','legacy'),legacy))
  const student=user('student'), guest=user('guest','anonymous')
  await assertFails(setDoc(shared(student,'assignments','legacy'),fixture('assignments','legacy','student')))
  await assertSucceeds(setDoc(shared(student,'assignments','legacy'),{...fixture('assignments','legacy','student'),creatorUid:'guest'}))
  await assertFails(deleteDoc(shared(student,'assignments','legacy')))
  await assertSucceeds(deleteDoc(shared(guest,'assignments','legacy')))
})
