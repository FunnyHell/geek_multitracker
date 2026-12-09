-dontwarn org.slf4j.**
-dontwarn io.ktor.**
-dontwarn java.lang.management.**
-keep class app.yearbook.android.** { *; }

# Glance создаёт обработчики кнопок виджетов по имени класса.
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }
