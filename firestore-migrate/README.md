# Перенесення JSON-бази в Firestore

У консолі Firebase **немає кнопки «імпорт JSON»**. Дані потрібно записати один раз цим скриптом.

## Крок 1: Ключ Firebase (Service Account)

1. Відкрийте [Firebase Console](https://console.firebase.google.com) → ваш проєкт **LiftManager**.
2. **Project settings** (іконка шестерні) → вкладка **Service accounts**.
3. Натисніть **Generate new private key** → збережіть файл.
4. Перейменуйте файл у **serviceAccountKey.json** і скопіюйте його в папку **firestore-migrate** (туди, де лежить цей README).

**Важливо:** файл `serviceAccountKey.json` не додавайте в Git (у .gitignore вже має бути).

## Крок 2: Файли JSON з даними

Потрібні два файли в тому ж форматі, що й у Gist:

- **data_lift.json** — ліфти (структура: `{ "header": [...], "data": [ [...], ... ] }`).
- **data_actions.json** — роботи (та сама структура).

Як отримати:

- **Варіант A:** У папці програми після роботи з даними з’являються локальні копії (якщо в коді є `saveLocally`). Шукайте їх у проєкті або в домашній папці користувача.
- **Варіант B:** Відкрийте у браузері RAW-посилання вашого Gist:
  - `https://gist.githubusercontent.com/USERNAME/GIST_ID/raw/data_lift.json`
  - `https://gist.githubusercontent.com/USERNAME/GIST_ID/raw/data_actions.json`  
  Збережіть сторінку як **data_lift.json** та **data_actions.json** у папку **firestore-migrate**.

## Крок 3: Встановити Node.js і залежності

На комп’ютері має бути встановлений [Node.js](https://nodejs.org/) (LTS).

У терміналі:

```bash
cd firestore-migrate
npm install firebase-admin
```

## Крок 4: Запустити міграцію

У папці **firestore-migrate** виконайте:

```bash
node migrate-to-firestore.js data_lift.json data_actions.json
```

Якщо файли лежать у іншому місці, вкажіть повні шляхи:

```bash
node migrate-to-firestore.js /шлях/до/data_lift.json /шлях/до/data_actions.json
```

Скрипт створить у Firestore:

- колекцію **lifts** — один документ на ліфт (ID = номер ліфта);
- колекцію **actions** — один документ на кожну роботу (ID згенерований).

Після успішного виконання перевірте дані в консолі Firebase → **Firestore Database** → колекції **lifts** та **actions**.

**Якщо виникає помилка "Quota exceeded" або "RESOURCE_EXHAUSTED":** на безкоштовному плані Spark Firestore має денні ліміти записів і обмеження по швидкості. Скрипт тепер пише по 100 документів за раз і робить паузу 2 секунди між batch — це має укладатися в квоту. Якщо квоту вже вичеркано, зачекайте до наступного дня (квота оновлюється) або перейдіть на план Blaze (оплата за використання).

## Що далі

Цей скрипт лише **переносить** дані з JSON у Firestore. Щоб програма LiftManager **працювала вже з Firestore** (читала/писала туди замість Gist), потрібно в проєкті додати підтримку Firebase (наприклад, Firebase Admin або клієнтський SDK) і змінити код у `CloudStorage` або окремому класі для роботи з Firestore.
