import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {spawnSync} from 'node:child_process';

test('the browser entry point and its imports parse as ES modules', async()=>{
  const entry = new URL('../../src/main/resources/static/app.js',import.meta.url);
  const source = await readFile(entry,'utf8');
  const files = [entry,...Array.from(source.matchAll(/from ['"](\.\/[^'"]+)['"]/g), m=>new URL(m[1],entry))];
  for (const file of files) {
    const result = spawnSync(process.execPath,['--input-type=module','--check','-'],{
      input:await readFile(file,'utf8'), encoding:'utf8'
    });
    assert.equal(result.status,0,file.pathname+'\n'+result.stderr);
  }
});
