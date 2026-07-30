(ns yamlscript.parser
  (:require [snakeyaml-engine.yamlscript :as parser]))

(def parse parser/parse)

(defn parse-test-case [yaml]
  (remove (fn [event]
            (= "DOC" (subs (:+ event) 1)))
          (parse yaml)))
