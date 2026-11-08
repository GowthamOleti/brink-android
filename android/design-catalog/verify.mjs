import {readFileSync, existsSync} from 'node:fs';
import assert from 'node:assert/strict';
import {catalog,categories} from './dist/catalog.js';
assert(catalog.length >= 80, 'Catalog must retain broad family/variant coverage');
assert.equal(new Set(catalog.map(c=>c.id)).size,catalog.length,'IDs must be unique');
const families=new Set(categories.map(c=>c[0]));
for(const c of catalog){assert.match(c.id,/^M3-[A-Z]{3}-\d{2}$/);assert(families.has(c.category));for(const k of ['name','kind','variant','api','usage','snippet','docs'])assert(c[k],`${c.id}: missing ${k}`);assert.equal(new URL(c.docs).hostname,'developer.android.com');}
for(const file of ['index.html','styles.css','app.js','fonts/google_sans.ttf','fonts/OFL.txt'])assert(existsSync(new URL(`./dist/${file}`,import.meta.url)),`Missing ${file}`);
const app=readFileSync(new URL('./dist/app.js',import.meta.url),'utf8');
for(const kind of new Set(catalog.map(c=>c.kind)))assert(app.includes(`case '${kind}':`),`No preview renderer for ${kind}`);
assert(!readFileSync(new URL('./dist/styles.css',import.meta.url),'utf8').includes('@import'),'Catalog must not require remote CSS/fonts');
console.log(`Catalog valid: ${catalog.length} unique studies, ${families.size-1} families, ${new Set(catalog.map(c=>c.kind)).size} demo types; local font and license present.`);
