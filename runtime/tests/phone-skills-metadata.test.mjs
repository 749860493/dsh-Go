import test from 'node:test';
import assert from 'node:assert/strict';
import { indexText, selectSkills, skillContent } from
  '../../app/android/app/src/main/assets/phone/skills.mjs';

const body = '## Entry\nOpen the app.\n\n## Steps\nSearch and verify.';
const item = overrides => ({
  name: 'phone-search', display: 'Search', description: 'Search a list', whenToUse: 'Find an item',
  apps: ['example.shop'], state: 'trial', updatedAt: 1,
  body: '---\nname: phone-search\n---\n\n' + body + '\n', ...overrides,
});
const scripted = overrides => item({ hasScript: true,
  scriptParameters: [{ name: 'query', label: 'Search text' }], needsRelearn: false, ...overrides });
const state = catalog => ({ enabled: true, catalog,
  selected: new Set(selectSkills(catalog, 'search').map(skill => skill.name)) });
const rows = text => text.split('\n').filter(line => line.startsWith('{')).map(line => JSON.parse(line));

test('the model index includes the saved script marker and parameter descriptions', () => {
  const text = indexText(state([scripted()]));
  const [row] = rows(text);
  assert.equal(row.hasScript, true);
  assert.deepEqual(row.scriptParameters, [{ name: 'query', label: 'Search text' }]);
  assert.equal(row.needsRelearn, undefined);
  assert.match(row.description, /\[脚本\]/);
  assert.match(text, /当 skill 工具声明参数执行能力时/);
  assert.match(text, /未声明时，继续按完整技能正文使用现有手机工具/);
});

test('full content adds only script metadata and keeps the complete original procedure', () => {
  const text = skillContent(scripted({ script: { steps: [{ text: 'NOT_MODEL_METADATA' }] } }));
  assert.match(text, /^## 脚本元数据\n/);
  assert.match(text, /"name":"query","label":"Search text"/);
  assert(text.endsWith('\n\n' + body));
  assert(!text.includes('NOT_MODEL_METADATA'));
});

test('legacy entries keep their original body and have no parameter-execution guidance', () => {
  const skill = item(), text = indexText(state([skill])), [row] = rows(text);
  assert.equal(skillContent(skill), body);
  assert.equal(row.hasScript, undefined);
  assert.equal(row.scriptParameters, undefined);
  assert.equal(row.needsRelearn, undefined);
  assert(!row.description.includes('[脚本]'));
  assert(!text.includes('参数执行'));
});

test('a relearn marker is visible without changing selection or the original procedure', () => {
  const skill = scripted({ needsRelearn: true, state: 'active' });
  const [row] = rows(indexText(state([skill])));
  assert.equal(row.name, skill.name);
  assert.equal(row.needsRelearn, true);
  assert.match(row.description, /\[需重新学习\]/);
  assert.match(skillContent(skill), /需要重新学习：是/);
  assert(skillContent(skill).endsWith(body));
});

test('suspended scripts and scopes without phone access remain absent from the index', () => {
  const active = scripted(), suspended = scripted({ name: 'phone-stopped', state: 'suspended' });
  assert.deepEqual(rows(indexText(state([active, suspended]))).map(row => row.name), [active.name]);
  assert.equal(indexText({ ...state([active]), enabled: false }), '');
});
