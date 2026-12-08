# Підключення LiftManager до Firebase Firestore

Програма тепер зберігає дані в **Firebase Firestore** замість GitHub Gist.

## 1. Ключ сервісного акаунта

1. Відкрийте [Firebase Console](https://console.firebase.google.com) → ваш проєкт **LiftManager**.
2. **Project settings** (шестерня) → вкладка **Service accounts**.
3. Натисніть **Generate new private key** і збережіть JSON-файл.
4. Помістіть файл в **одне** з місць (у порядку перевірки):
   - змінна середовища **FIREBASE_SERVICE_ACCOUNT** = повний шлях до файлу;
   - або папка **`java/`** у проєкті: **`java/serviceAccountKey.json`** (запускайте програму з кореня проєкту LiftManager);
   - або файл **`~/.liftmanager/firebase-service-account.json`** (папку створіть при потребі);
   - або файл **`~/LiftManagerData/serviceAccountKey.json`**;
   - або файл **`serviceAccountKey.json`** у поточній робочій директорії (наприклад, поруч із JAR).

**Важливо:** не додавайте цей файл у Git і не публікуйте його — він дає повний доступ до вашої бази.

## 2. Структура даних у Firestore

- **Колекція `lifts`** — один документ на ліфт, ID документа = номер ліфта. Поля: Номер ліфта, Адреса, Статус, Закріплений за, Модель, Виробник, Замовник, Організація.
- **Колекція `actions`** — один документ на кожну роботу (ID згенерований). Поля: lift_number, date, day, time, job, worker.

Якщо ви вже запускали міграцію з папки `firestore-migrate`, ці колекції вже створені і заповнені.

## 3. Робота тільки через базу

Програма працює **напряму з Firestore** і потребує інтернет-з’єднання. Це дозволяє одночасну роботу з одними даними на кількох комп’ютерах (2–5 і більше).

## 4. Збірка проєкту

Після додавання Firebase потрібно оновити залежності:

```bash
mvn clean compile
```

або

```bash
mvn package
```

При першому запуску Maven завантажить Firebase Admin SDK.
