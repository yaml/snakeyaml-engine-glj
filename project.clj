(defproject org.yamlstar/snakeyaml-engine "0.1.1"
  :description "A fast pure-Clojure port of the SnakeYAML Engine parser"
  :url "https://github.com/yaml/snakeyaml-engine-clj"

  :license
  {:name "Apache License, Version 2.0"
   :url "https://www.apache.org/licenses/LICENSE-2.0"}

  :scm
  {:name "git"
   :url "https://github.com/yaml/snakeyaml-engine-clj"
   :tag "HEAD"}

  :dependencies
  [[org.clojure/clojure "1.12.0"]]

  :plugins
  [[io.github.borkdude/lein-lein2deps "0.1.0"]]

  :source-paths ["src"]
  :test-paths ["test"]

  :deploy-repositories
  [["clojars"
    {:url "https://repo.clojars.org"
     :username :env/clojars_username
     :password :env/clojars_password
     :sign-releases false}]]

  :profiles
  {:test-suite {:test-paths ["test-suite"]}}

  :prep-tasks
  [["lein2deps" "--write-file" "deps.edn" "--print" "false"]])
