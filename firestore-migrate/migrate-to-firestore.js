/**
 * Міграція даних LiftManager з JSON (Gist/файл) у Firestore.
 *
 * Потрібно:
 * 1. Firebase Console → Project Settings → Service accounts → Generate new private key
 * 2. Зберегти ключ як serviceAccountKey.json у цій папці (або вказати шлях у FIREBASE_SERVICE_ACCOUNT)
 * 3. Запустити:
 *    Обидва файли: node migrate-to-firestore.js data_lift.json data_actions.json
 *    Тільки роботи: node migrate-to-firestore.js data_actions.json   (флаги --no-clear ігноруються як шляхи)
 *    Без аргументів: використовуються data_lift.json та data_actions.json з поточної папки
 */

import { initializeApp, cert } from 'firebase-admin/app';
import { getFirestore } from 'firebase-admin/firestore';
import { readFileSync, existsSync } from 'fs';
import { createRequire } from 'module';
const require = createRequire(import.meta.url);

const LIFT_HEADERS = ['Номер ліфта', 'Адреса', 'Статус', 'Закріплений за', 'Модель', 'Виробник', 'Замовник', 'Організація'];
const ACTION_HEADERS = ['lift_number', 'date', 'day', 'time', 'job', 'worker'];

function loadJson(pathOrUrl) {
  if (!pathOrUrl) return null;
  if (pathOrUrl.startsWith('http')) {
    console.log('  Завантаження з URL поки не реалізовано. Використовуйте локальні файли.');
    return null;
  }
  if (!existsSync(pathOrUrl)) {
    console.warn('  Файл не знайдено:', pathOrUrl);
    return null;
  }
  const raw = readFileSync(pathOrUrl, 'utf8');
  return JSON.parse(raw);
}

function rowToObject(headers, row) {
  const obj = {};
  headers.forEach((h, i) => { obj[h] = (row[i] != null ? row[i] : ''); });
  return obj;
}

const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Розмір batch і пауза між batch — щоб не перевищити квоту Firestore (Spark). */
const BATCH_SIZE = 100;
const DELAY_BETWEEN_BATCHES_MS = 2000;

async function main() {
  const args = process.argv.slice(2).filter((a) => !a.startsWith('--'));
  let liftPath, actionsPath;
  if (args.length === 0) {
    liftPath = 'data_lift.json';
    actionsPath = 'data_actions.json';
  } else if (args.length === 1) {
    liftPath = null;
    actionsPath = args[0];
  } else {
    liftPath = (args[0] === '' || args[0] === '.' || args[0] === 'skip') ? null : args[0];
    actionsPath = (args[1] === '' || args[1] === '.' || args[1] === 'skip') ? null : args[1];
    if (!liftPath) liftPath = 'data_lift.json';
    if (!actionsPath) actionsPath = 'data_actions.json';
  }

  const serviceAccountPath = process.env.FIREBASE_SERVICE_ACCOUNT || 'serviceAccountKey.json';
  if (!existsSync(serviceAccountPath)) {
    console.error('Помилка: не знайдено ключ сервісного акаунта Firebase.');
    console.error('1. Firebase Console → Project Settings → Service accounts → Generate new private key');
    console.error('2. Збережіть файл як:', serviceAccountPath);
    process.exit(1);
  }

  const serviceAccount = JSON.parse(readFileSync(serviceAccountPath, 'utf8'));
  console.log('Підключення до Firebase...');
  const app = initializeApp({ credential: cert(serviceAccount) });
  const db = getFirestore(app, 'lifts');

  console.log('Читаємо JSON...');
  const liftJson = loadJson(liftPath);
  const actionsJson = loadJson(actionsPath);
  const liftCount = (liftJson && liftJson.data) ? liftJson.data.length : 0;
  const actionsCount = (actionsJson && actionsJson.data) ? actionsJson.data.length : 0;
  console.log('  Ліфтів у файлі:', liftCount, '| Робіт у файлі:', actionsCount);

  if (liftJson && liftJson.data && Array.isArray(liftJson.data)) {
    let count = 0;
    const totalBatches = Math.ceil(liftJson.data.length / BATCH_SIZE);
    console.log('  (batch по', BATCH_SIZE, 'записів, пауза', DELAY_BETWEEN_BATCHES_MS / 1000, 'с — щоб не перевищити квоту Firestore)');
    for (let i = 0; i < liftJson.data.length; i += BATCH_SIZE) {
      if (i > 0) await delay(DELAY_BETWEEN_BATCHES_MS);
      const batchNum = Math.floor(i / BATCH_SIZE) + 1;
      process.stdout.write(`  Запис ліфтів: batch ${batchNum}/${totalBatches}...`);
      const batch = db.batch();
      const chunk = liftJson.data.slice(i, i + BATCH_SIZE);
      for (const row of chunk) {
        if (!row || row.length < 1) continue;
        const num = row[0];
        if (!num) continue;
        const ref = db.collection('lifts').doc(String(num));
        batch.set(ref, rowToObject(LIFT_HEADERS, row));
        count++;
      }
      await batch.commit();
      console.log(' ок');
    }
    console.log('Ліфти: записано', count, 'документів у колекцію lifts');
  } else if (!liftJson) {
    console.log('Ліфти: файл не задано або не знайдено, пропущено.');
  } else {
    console.log('Ліфти: невалідний формат JSON (очікується { data: [...] }), пропущено.');
  }

  if (actionsJson && actionsJson.data && Array.isArray(actionsJson.data)) {
    let count = 0;
    const totalBatches = Math.ceil(actionsJson.data.length / BATCH_SIZE);
    console.log('  (batch по', BATCH_SIZE, 'записів, пауза', DELAY_BETWEEN_BATCHES_MS / 1000, 'с)');
    for (let i = 0; i < actionsJson.data.length; i += BATCH_SIZE) {
      if (i > 0) await delay(DELAY_BETWEEN_BATCHES_MS);
      const batchNum = Math.floor(i / BATCH_SIZE) + 1;
      process.stdout.write(`  Запис робіт: batch ${batchNum}/${totalBatches}...`);
      const batch = db.batch();
      const chunk = actionsJson.data.slice(i, i + BATCH_SIZE);
      for (const row of chunk) {
        if (!row || row.length < 5) continue;
        const ref = db.collection('actions').doc();
        batch.set(ref, rowToObject(ACTION_HEADERS, row));
        count++;
      }
      await batch.commit();
      console.log(' ок');
    }
    console.log('Роботи: записано', count, 'документів у колекцію actions');
  } else if (!actionsJson) {
    console.log('Роботи: файл не задано або не знайдено, пропущено.');
  } else {
    console.log('Роботи: невалідний формат JSON, пропущено.');
  }

  console.log('Готово.');
  setImmediate(() => process.exit(0));
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
