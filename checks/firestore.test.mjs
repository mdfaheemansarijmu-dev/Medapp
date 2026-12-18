import {before, after, test} from 'node:test'
import {readFileSync} from 'node:fs'
import {initializeTestEnvironment, assertSucceeds, assertFails} from '@firebase/rules-unit-testing'
import {doc, getDoc, setDoc, deleteDoc, getDocs, collection} from 'firebase/firestore'
let env
const user = uid => env.authenticatedContext(uid, {firebase:{sign_in_provider:'password'}}).firestore()
before(async () => {
  env = await initializeTestEnvironment({projectId:'demo-medpulse',firestore:{rules:readFileSync('firestore.rules','utf8')}})
  await env.withSecurityRulesDisabled(async ctx => {
    const db=ctx.firestore()
    for (const role of ['student','representative','admin'])
      await setDoc(doc(db,'batch_memberships/A/members/'+role),{role})
  })
})
after(async () => env?.cleanup())
test('only trusted membership grants access',async () => {
  for(const db of [env.unauthenticatedContext().firestore(),user('outsider'),
      env.authenticatedContext('admin',{firebase:{sign_in_provider:'anonymous'}}).firestore()]){
    const notice=doc(db,'shared_batches/A/notices/1')
    await assertFails(getDoc(notice))
    await assertFails(setDoc(notice,{title:'test'}))
  }
  const db=user('student')
  await assertFails(setDoc(doc(db,'batch_memberships/A/members/student'),{role:'admin'}))
  await assertSucceeds(setDoc(doc(db,'users/student'),{role:'admin'}))
  await assertFails(getDoc(doc(db,'users/other/profile/info')))
  await assertSucceeds(setDoc(doc(db,'users/student/profile/info'),{name:'Test'}))
  await assertFails(setDoc(doc(db,'users/other'),{}))
  await assertFails(setDoc(doc(db,'ai_usage/student'),{count:0}))
})
test('role and batch boundaries',async () => {
  for(const role of ['student','representative','admin']){
    const db=user(role)
    await assertFails(getDoc(doc(db,'shared_batches/B/assignments/1')))
    await assertFails(setDoc(doc(db,'shared_batches/A/unknown/1'),{}))
    for(const kind of ['notices','assignments','assessments','completed_chapters','timetable']){
      const col=collection(db,'shared_batches/A/'+kind)
      await assertSucceeds(getDocs(col))
      const check=role==='student'?assertFails:assertSucceeds
      await check(setDoc(doc(col,'1'),{title:'test'}))
      await check(deleteDoc(doc(col,'1')))
    }
  }
})
