/**
 * Нормалізує doc id робіт у Firestore:
 * - прибирає \n у полі job (і в doc id)
 * - об'єднує дублікати з однаковим ключем
 *
 * Запуск: node normalize-action-doc-ids.js
 * (потрібен serviceAccountKey.json у цій папці)
 */

import { initializeApp, cert } from 'firebase-admin/app';
import { getFirestore } from 'firebase-admin/firestore';
import { readFileSync, existsSync } from 'fs';

const BATCH_SIZE = 100;
const DELAY_MS = 1500;

function normLift(n) {
  const s = String(n ?? '').trim();
  return s.endsWith('.00') && /^\d+\.00$/.test(s) ? s.replace('.00', '') : s;
}

function normTime(t) {
  const s = String(t ?? '').trim();
  const dot = s.indexOf('.');
  if (dot < 0) return s;
  let h = s.slice(0, dot).replace(/^0+(?=\d)/, '');
  let m = s.slice(dot + 1);
  if (m.length === 1) m += '0';
  return `${h}.${m}`;
}

function normJob(j) {
  return String(j ?? '').replace(/\r\n/g, '\n').replace(/\r/g, '\n').replace(/\n/g, ' ').replace(/\s+/g, ' ').trim();
}

function actionKey(data) {
  return [
    normLift(data.lift_number),
    String(data.date ?? '').trim(),
    normTime(data.time),
    normJob(data.job),
    String(data.worker ?? '').trim(),
  ].join('|');
}

function safeDocId(key) {
  return key.replace(/\//g, '_').slice(0, 1500);
}

const delay = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  const keyPath = process.env.FIREBASE_SERVICE_ACCOUNT || 'serviceAccountKey.json';
  if (!existsSync(keyPath)) {
    console.error('Не знайдено', keyPath);
    process.exit(1);
  }
  const sa = JSON.parse(readFileSync(keyPath, 'utf8'));
  const app = initializeApp({ credential: cert(sa) });
  const db = getFirestore(app, 'lifts');

  console.log('Завантаження всіх робіт...');
  const snap = await db.collection('actions').get();
  console.log('Всього документів:', snap.size);

  const bySafeId = new Map();
  let needsFix = 0;

  for (const doc of snap.docs) {
    const data = doc.data();
    const key = actionKey(data);
    const targetId = safeDocId(key);
    const cleanData = {
      lift_number: data.lift_number ?? '',
      date: data.date ?? '',
      day: data.day ?? '',
      time: data.time ?? '',
      job: normJob(data.job),
      worker: data.worker ?? '',
    };
    const bad = doc.id !== targetId || String(data.job ?? '').includes('\n');
    if (bad) needsFix++;

    if (!bySafeId.has(targetId)) {
      bySafeId.set(targetId, { targetId, cleanData, oldIds: new Set() });
    }
    bySafeId.get(targetId).oldIds.add(doc.id);
  }

  console.log('Потребують виправлення:', needsFix);
  console.log('Унікальних ключів:', bySafeId.size);

  let moved = 0;
  let deleted = 0;
  const entries = [...bySafeId.values()].filter((e) => {
    return e.oldIds.size > 1 || e.oldIds.has(e.targetId) === false || [...e.oldIds].some((id) => id !== e.targetId);
  });

  console.log('Операцій:', entries.length);

  for (let i = 0; i < entries.length; i += BATCH_SIZE) {
    if (i > 0) await delay(DELAY_MS);
    const batch = db.batch();
    const chunk = entries.slice(i, i + BATCH_SIZE);
    for (const { targetId, cleanData, oldIds } of chunk) {
      batch.set(db.collection('actions').doc(targetId), cleanData, { merge: true });
      for (const oldId of oldIds) {
        if (oldId !== targetId) {
          batch.delete(db.collection('actions').doc(oldId));
          deleted++;
        }
      }
      moved++;
    }
    await batch.commit();
    process.stdout.write(`\r  ${Math.min(i + BATCH_SIZE, entries.length)}/${entries.length}`);
  }

  console.log('\nГотово. Нормалізовано ключів:', moved, '| видалено старих doc:', deleted);
  process.exit(0);
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
