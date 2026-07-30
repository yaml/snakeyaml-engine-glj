(ns snakeyaml-engine.test-runner
  (:require [clojure.test :as test]
            [snakeyaml-engine.api-test]
            [snakeyaml-engine.core-test]
            [snakeyaml-engine.reader-test]
            [snakeyaml-engine.scanner-test]
            [snakeyaml-engine.types-test]))

(defn -main [& _]
  (let [{:keys [fail error]}
        (test/run-tests 'snakeyaml-engine.api-test
                        'snakeyaml-engine.types-test
                        'snakeyaml-engine.reader-test
                        'snakeyaml-engine.scanner-test
                        'snakeyaml-engine.core-test)]
    (when (pos? (+ fail error))
      (throw (ex-info "Tests failed" {:fail fail :error error})))))
