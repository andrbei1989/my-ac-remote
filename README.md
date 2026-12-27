# Мой кондиционер

Приложение для Android, которое управляет своим кондиционером Midea: дома по Wi-Fi, вне дома через облако MSmartHome. Неофициальное, с компанией Midea не связано.

**Скачать:** [my-ac.apk](https://github.com/andrbei1989/my-ac-remote/releases/latest/download/my-ac.apk)

- Нужен Android 7 или новее и аккаунт MSmartHome (почта и пароль), к которому подключён кондиционер.
- Пароль и ключи хранятся зашифрованными только на телефоне. В этом репозитории их нет.
- Сделано для кондиционера 00000Q1B.

Сборка: положить build-tools 35 в `sdk/android-15`, `android.jar` платформы 34 в `sdk/android-34`, затем `KS=ключ.jks KSPASS_FILE=файл_с_паролем ./build.sh`.
