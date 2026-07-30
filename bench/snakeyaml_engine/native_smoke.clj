(ns snakeyaml-engine.native-smoke
  (:require [snakeyaml-engine.core :as engine]
            [snakeyaml-engine.yamlscript :as ys]))

(defn -main [& _]
  (let [events (engine/parse-string
                "# comment\nkey: [one, \"two\"]\n"
                {:parse-comments? true})
        ys-events (ys/parse "key: [one, \"two\"]\n")]
    (when-not (= 1 (count (filter #(= :comment (:event %)) events)))
      (throw (ex-info "native comment parsing failed" {})))
    (when-not (= ["+MAP" "=VAL" "+SEQ" "=VAL" "=VAL"
                  "-SEQ" "-MAP" "-DOC"]
                 (mapv :+ ys-events))
      (throw (ex-info "native YAMLScript event adaptation failed" {})))
    (println "ok")))
