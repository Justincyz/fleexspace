// 文件说明：三端接口契约覆盖盘点脚本。用途：机械统计 contracts/ 三端+集成契约每个接口
// 是否在后端测试/QA API/Cucumber/E2E/前端测试中被引用（路径尾两段匹配），输出覆盖率与未覆盖清单。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试专项。关联：开发文档/三端接口测试矩阵-20261230.md。
// 用法：node qa/automation/api-contract-coverage.mjs [--json]
import fs from 'node:fs'; import path from 'node:path';
const root = process.cwd();
const ends = [['OMP','contracts/omp.openapi.yaml'],['OMS','contracts/oms.openapi.yaml'],['WMS','contracts/wms.openapi.yaml'],['INT','contracts/integration.openapi.yaml']];
const ops=[];
for (const [end,f] of ends){ let p=null;
  for (const line of fs.readFileSync(path.join(root,f),'utf8').split('\n')){
    const m=line.match(/^  (\/[^:]+):/); if(m)p=m[1];
    const mm=line.match(/^    (get|post|put|patch|delete):/); if(mm&&p)ops.push({end,method:mm[1].toUpperCase(),path:p});
  } }
function walk(dir,out=[]){ if(!fs.existsSync(dir))return out;
  for(const e of fs.readdirSync(dir,{withFileTypes:true})){ if(e.name==='node_modules'||e.name==='target')continue;
    const fp=path.join(dir,e.name); if(e.isDirectory())walk(fp,out); else if(/\.(java|ts|feature|mjs)$/.test(e.name))out.push(fp);} return out; }
const files=[...walk(path.join(root,'backend')).filter(f=>f.includes('/src/test/')),
  ...walk(path.join(root,'qa/automation')),...walk(path.join(root,'qa/e2e/tests')),
  ...walk(path.join(root,'frontend')).filter(f=>f.endsWith('.spec.ts'))];
const corpus=files.map(f=>fs.readFileSync(f,'utf8'));
for(const op of ops){ const segs=op.path.split('/').filter(s=>s&&!s.startsWith('{'));
  const key=segs.slice(-2).join('/'); op.covered=corpus.some(c=>c.includes(key)); }
const summary={}; for(const [end] of ends){ const s=ops.filter(o=>o.end===end);
  summary[end]={total:s.length,covered:s.filter(o=>o.covered).length}; }
if(process.argv.includes('--json')) console.log(JSON.stringify({summary,uncovered:ops.filter(o=>!o.covered)},null,1));
else { for(const [end] of ends) console.log(end,summary[end].covered+'/'+summary[end].total);
  console.log('TOTAL',ops.filter(o=>o.covered).length+'/'+ops.length); }
