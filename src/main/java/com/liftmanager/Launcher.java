package com.liftmanager;

import javafx.application.Application;

/**
 * Точка входу для fat JAR / jpackage:
 * JavaFX очікує запуск через Application.launch(), а не через main() класу, що extends Application.
 */
public class Launcher {
    public static void main(String[] args) {
        Application.launch(LiftViewerFX.class, args);
    }
}
