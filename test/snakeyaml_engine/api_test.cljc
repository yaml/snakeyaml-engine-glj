(ns snakeyaml-engine.api-test
  (:require [clojure.test :refer [deftest is testing]]
            [snakeyaml-engine.core :as engine]
            [snakeyaml-engine.yamlscript :as ys]))

(deftest engine-event-contract
  (let [events (engine/parse-string "key: [one, two]\n")]
    (is (= [:stream-start :document-start :mapping-start
            :scalar :sequence-start :scalar :scalar
            :sequence-end :mapping-end :document-end :stream-end]
           (mapv :event events)))
    (is (= {:line 0 :column 0 :index 0}
           (:start (first events))))
    (is (= :plain (:style (nth events 3))))
    (is (true? (:flow? (nth events 4))))
    (is (= {:line 0 :column 0 :index 0}
           (:start (nth events 2))))))

(deftest marks-can-be-disabled
  (is (every? #(not (or (contains? % :start)
                        (contains? % :end)))
              (engine/parse-string "a: b\n" {:use-marks? false}))))

(deftest version-directives-use-yaml-12-productions
  (doseq [[version expected] [["1.0" [1 0]]
                              ["1.1" [1 1]]
                              ["1.2" [1 2]]]]
    (let [events (engine/parse-string
                  (str "%YAML " version "\n---\nkey: value\n"))
          document (first (filter #(= :document-start (:event %)) events))]
      (is (= expected (:version document)))))
  (is (thrown? #?(:clj Exception :glj go/any)
               (engine/parse-string "%YAML 2.0\n---\na\n"))))

(deftest parser-settings
  (is (thrown? #?(:clj Exception :glj go/any)
               (engine/parse-string "abcd" {:code-point-limit 3})))
  (is (= "😀"
         (:value
          (first
           (filter #(= :scalar (:event %))
                   (engine/parse-string
                    "😀" {:code-point-limit 1}))))))
  (is (= 2
         (count
          (filter #(= :document-start (:event %))
                  (engine/parse-string
                   "---\nab\n---\ncd\n"
                   {:code-point-limit 7})))))
  (is (= [9 9]
         (:version
          (first
           (filter #(= :document-start (:event %))
                   (engine/parse-string
                    "%YAML 2.0\n---\na\n"
                    {:version-fn (constantly [9 9])})))))))

(deftest comments-are-opt-in
  (let [input "# head\nkey: value # side\n\n# tail\n"
        without (engine/parse-string input)
        with (engine/parse-string input {:parse-comments? true})
        comments (filterv #(= :comment (:event %)) with)]
    (is (empty? (filter #(= :comment (:event %)) without)))
    (is (= [:block :in-line :blank-line :block]
           (mapv :comment-type comments)))
    (is (= [" head" " side" "\n" " tail"]
           (mapv :value comments)))))

(deftest yamlscript-adapter-contract
  (let [events (ys/parse "key: [one, \"two\"]\n")]
    (is (= ["+MAP" "=VAL" "+SEQ" "=VAL" "=VAL"
            "-SEQ" "-MAP" "-DOC"]
           (mapv :+ events)))
    (is (= "key" (:= (nth events 1))))
    (is (= "two" (:$ (nth events 4))))
    (is (= [0 0 0] (:< (meta (first events))))))
  (is (= "ys-0"
         (:! (first (ys/parse "#!/usr/bin/env ys-0\nfoo: bar\n"))))))
