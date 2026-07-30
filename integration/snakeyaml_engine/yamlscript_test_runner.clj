(ns snakeyaml-engine.yamlscript-test-runner
  (:require [clojure.test :as test]
            [yamlscript.parser-test]))

(defn -main [& _]
  (let [{:keys [fail error]}
        (test/run-tests 'yamlscript.parser-test)]
    (when (pos? (+ fail error))
      (throw
       (ex-info "YAMLScript parser integration tests failed"
                {:fail fail :error error})))))
