# Compilação do APK

O repositório compila o APK de depuração automaticamente pelo GitHub Actions em cada envio para a branch `main`.

O artefato gerado fica disponível na execução concluída do workflow **Build Android APK**, com o nome `grupo-assistencia-debug-apk`.

Para compilar manualmente, use Java 17, Android SDK com API 35 e Gradle 8.9; execute `gradle app:assembleDebug` na raiz do repositório.
