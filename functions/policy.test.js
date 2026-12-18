const test=require('node:test')
const assert=require('node:assert/strict')
const {modelFor,payload,nextUsage}=require('./policy')
test('only approved models and operation',()=>{
  assert.equal(modelFor('/v1beta/models/gemini-2.5-flash:generateContent'),'gemini-2.5-flash')
  assert.equal(modelFor('/v1beta/models/unknown:generateContent'),null)
  assert.equal(modelFor('/v1beta/models/gemini-2.5-flash:other'),null)
})
test('reject empty prompts and restrict output',()=>{
  assert.equal(payload({contents:[]}),null)
  const body=payload({contents:[{}],tools:[{}],generationConfig:{maxOutputTokens:50000}})
  assert.equal(body.generationConfig.maxOutputTokens,8192)
  assert.equal(body.tools,undefined)
})
test('daily limits and rollover',()=>{
  assert.equal(nextUsage({count:10,day:'A'},'A',10),null)
  assert.equal(nextUsage({count:300,day:'A'},'A',300),null)
  assert.deepEqual(nextUsage({count:10,day:'A'},'B',10),{day:'B',count:1})
})
