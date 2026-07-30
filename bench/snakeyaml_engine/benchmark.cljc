;; SPDX-License-Identifier: MIT
(ns snakeyaml-engine.benchmark
  (:require [snakeyaml-engine.cases :as cases]
            [snakeyaml-engine.core :as yaml]))

(defn- time-one [text iterations]
  (let [start (System/nanoTime)]
    (dotimes [_ iterations]
      (yaml/parse-string text))
    (/ (double (- (System/nanoTime) start)) 1000000.0)))

(defn- run-case [[name text iterations]]
  ;; Warm the parser before collecting a small, robust sample.
  (dotimes [_ 2]
    (time-one text iterations))
  (let [runs (sort (repeatedly 5 #(time-one text iterations)))
        fastest (first runs)
        median (nth runs 2)]
    (prn {:case name
          :bytes (count (.getBytes text "UTF-8"))
          :iterations iterations
          :minimum-ms fastest
          :median-ms median})))

(defn -main [& wanted]
  (let [selected (if (seq wanted)
                   (filter #(contains? (set wanted) (first %)) cases/cases)
                   cases/cases)]
    (doseq [case selected]
      (run-case case))))
