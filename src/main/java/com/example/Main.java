package com.example;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class Main {
    private static final Pattern IGNORED = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\r\\n]*|\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\])*+\"|'(?:\\\\.|[^'\\\\])*+'");
    private static final Pattern DECLARATION = Pattern.compile("\\b(?:class|interface)\\s+([\\w$]+)\\s*([^\\{]*)\\{", Pattern.DOTALL);
    private static final Pattern RELATION = Pattern.compile("\\b(extends|implements)\\s+([^\\{]+?)(?=\\b(?:extends|implements)\\b|$)", Pattern.DOTALL);
    private static final Pattern TYPE = Pattern.compile("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*+");

    private static final Path STOP = Path.of("");

    private record FileResult(Map<String, Set<String>> index, IOException error) {}

    public static void main(String[] args) throws IOException, InterruptedException {
        String projectPath = "C:/Users/Пользователь/spring-framework";
        int threadCount = 4;
        Path root = Path.of(projectPath);
        List<Path> files;

        try (Stream<Path> paths = Files.walk(root)) {
            files = paths.filter(path -> path.toString().endsWith(".java"))
                    .filter(Files::isRegularFile)
                    .toList();
        }

        BlockingQueue<Path> tasks = new LinkedBlockingQueue<>(32);
        BlockingQueue<FileResult> results = new LinkedBlockingQueue<>(32);
        Map<String, Set<String>> index = new TreeMap<>();

        Thread[] workers = new Thread[threadCount];
        for (int i = 0; i < workers.length; i++) {
            workers[i] = new Thread(() -> processFiles(tasks, results));
            workers[i].start();
        }

        Thread producer = new Thread(() -> submitFiles(files, tasks, threadCount));
        producer.start();

        IOException error = null;
        try {
            for (int i = 0; i < files.size(); i++) {
                FileResult result = results.take();
                if (result.error() != null && error == null) error = result.error();
                result.index().forEach((parent, children) ->
                        index.computeIfAbsent(parent, key -> new TreeSet<>()).addAll(children));
            }
            producer.join();
            for (Thread worker : workers) worker.join();
        } finally {
            producer.interrupt();
            for (Thread worker : workers) worker.interrupt();
        }
        if (error != null) throw error;

        System.out.println("Java-файлов найдено: " + files.size());
        System.out.println("Типов в индексе: " + index.size());
        index.forEach((parent, children) -> System.out.println(parent + " -> " + String.join(", ", children)));

        Set<String> leaves = new TreeSet<>(index.keySet());
        index.values().forEach(leaves::addAll);
        index.forEach((parent, children) -> {
            if (!children.isEmpty()) leaves.remove(parent);
        });
        System.out.println("Листьев: " + leaves.size());
    }

    private static void submitFiles(List<Path> files, BlockingQueue<Path> tasks, int threadCount) {
        try {
            for (Path file : files) tasks.put(file);
            for (int i = 0; i < threadCount; i++) tasks.put(STOP);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void processFiles(BlockingQueue<Path> tasks, BlockingQueue<FileResult> results) {
        try {
            while (true) {
                Path file = tasks.take();
                if (STOP.equals(file)) return;
                results.put(indexFile(file));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static FileResult indexFile(Path file) {
        try {
            Map<String, Set<String>> index = new HashMap<>();
            addRelations(Files.readString(file), index);
            return new FileResult(index, null);
        } catch (IOException | RuntimeException e) {
            return new FileResult(Map.of(), new IOException("Не удалось обработать файл " + file, e));
        }
    }

    private static void addRelations(String source, Map<String, Set<String>> index) {
        Matcher declarations = DECLARATION.matcher(IGNORED.matcher(source).replaceAll(" "));
        while (declarations.find()) {
            String child = declarations.group(1);
            index.putIfAbsent(child, new HashSet<>());
            Matcher relations = RELATION.matcher(withoutGenerics(declarations.group(2)));
            while (relations.find()) {
                for (String part : relations.group(2).split(",")) {
                    Matcher type = TYPE.matcher(part);
                    if (type.find()) {
                        String parent = type.group();
                        Set<String> children = index.getOrDefault(parent, new HashSet<>());
                        children.add(child);
                        index.put(parent, children);
                    }
                }
            }
        }
    }

    private static String withoutGenerics(String text) {
        StringBuilder result = new StringBuilder();
        int depth = 0;
        for (char symbol : text.toCharArray()) {
            if (symbol == '<') depth++;
            else if (symbol == '>') depth--;
            else if (depth == 0) result.append(symbol);
        }
        return result.toString();
    }
}
