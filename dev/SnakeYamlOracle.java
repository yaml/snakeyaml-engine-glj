// Copyright 2026 The snakeyaml-engine-clj Contributors
// SPDX-License-Identifier: Apache-2.0

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Parse;
import org.snakeyaml.engine.v2.events.Event;

/**
 * Emits a compact differential-test snapshot from the pinned Java engine.
 * Output columns are case path, OK/ERR, and Base64-encoded event text.
 */
public final class SnakeYamlOracle {
  private SnakeYamlOracle() {}

  public static void main(String[] args) throws Exception {
    Path root = Path.of(args[0]).toAbsolutePath().normalize();
    boolean parseComments = args.length > 1 && args[1].equals("--comments");
    List<Path> cases = new ArrayList<>();
    try (Stream<Path> paths = Files.walk(root, 2)) {
      paths.filter(Files::isDirectory)
          .filter(path -> Files.isRegularFile(path.resolve("in.yaml")))
          .forEach(cases::add);
    }
    cases.sort(Comparator.comparing(Path::toString));
    Base64.Encoder encoder = Base64.getEncoder();
    for (Path path : cases) {
      String id = root.relativize(path).toString().replace('\\', '/');
      try {
        String yaml = Files.readString(path.resolve("in.yaml"), StandardCharsets.UTF_8);
        Iterable<Event> parsed =
            new Parse(
                    LoadSettings.builder()
                        .setLabel(id)
                        .setParseComments(parseComments)
                        .build())
                .parseString(yaml);
        StringBuilder events = new StringBuilder();
        for (Event event : parsed) {
          events.append(event.toString()).append('\n');
        }
        String encoded =
            encoder.encodeToString(events.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(id + "\tOK\t" + encoded);
      } catch (RuntimeException error) {
        String message = error.getClass().getName() + ": " + error.getMessage();
        String encoded =
            encoder.encodeToString(message.getBytes(StandardCharsets.UTF_8));
        System.out.println(id + "\tERR\t" + encoded);
      }
    }
  }
}
