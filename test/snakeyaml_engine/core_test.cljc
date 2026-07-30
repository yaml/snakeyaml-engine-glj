(ns snakeyaml-engine.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [snakeyaml-engine.core :as engine]))

(defn- legacy-event [event]
  (cond-> {:event (str/replace (name (:event event)) "-" "_")}
    (:flow? event) (assoc :flow true)
    (and (contains? event :flow?) (not (:flow? event))) (assoc :flow false)
    (:explicit? event) (assoc :explicit true)
    (:anchor event) (assoc :anchor (:anchor event))
    (:alias event) (assoc :name (:alias event))
    (:tag event) (assoc :tag (:tag event))
    (contains? event :value) (assoc :value (:value event))))

(defn- parse [yaml]
  (mapv legacy-event (engine/parse-string yaml)))

(deftest parses-simple-mapping-events
  (is (= [{:event "stream_start"}
          {:event "document_start"}
          {:event "mapping_start" :flow false}
          {:event "scalar" :value "name"}
          {:event "scalar" :value "YAML"}
          {:event "mapping_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse "name: YAML\n"))))

(deftest parses-flow-sequence-events
  (is (= [{:event "stream_start"}
          {:event "document_start"}
          {:event "sequence_start" :flow true}
          {:event "scalar" :value "a"}
          {:event "scalar" :value "b"}
          {:event "sequence_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse "[a, b]\n"))))

(deftest accepts-trailing-flow-collection-commas
  (is (= (parse "[a, b]\n")
         (parse "[a, b,]\n")))
  (is (= (parse "{a: b}\n")
         (parse "{a: b,}\n"))))

(deftest normalizes-missing-final-newline
  (is (= (parse "name: YAML\n")
         (parse "name: YAML"))))

(deftest parses-nested-flow-sequences
  (is (= [{:event "stream_start"}
          {:event "document_start"}
          {:event "sequence_start" :flow true}
          {:event "sequence_start" :flow true}
          {:event "scalar" :value "a"}
          {:event "sequence_end"}
          {:event "sequence_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse "[[a]]\n"))))

(deftest parses-flow-sequence-as-mapping-key
  (is (= [{:event "stream_start"}
          {:event "document_start"}
          {:event "mapping_start" :flow false}
          {:event "sequence_start" :flow true}
          {:event "scalar" :value "a"}
          {:event "sequence_end"}
          {:event "scalar" :value "b"}
          {:event "mapping_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse "[a]: b\n"))))

(deftest folds-multiline-flow-scalar
  (is (= [{:event "stream_start"}
          {:event "document_start"}
          {:event "sequence_start" :flow true}
          {:event "scalar" :value "a b"}
          {:event "sequence_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse "[a\n b]\n"))))

(deftest parses-anchors-tags-and-aliases
  (is (= [{:event "stream_start"}
          {:event "document_start"}
          {:event "sequence_start" :flow true}
          {:event "scalar" :value "a" :anchor "x"}
          {:event "alias" :name "x"}
          {:event "scalar" :value "b"
           :tag "tag:yaml.org,2002:str"}
          {:event "sequence_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse "[&x a, *x, !!str b]\n"))))

(deftest parses-explicit-documents
  (is (= [{:event "stream_start"}
          {:event "document_start" :explicit true}
          {:event "sequence_start" :flow true}
          {:event "scalar" :value "a"}
          {:event "sequence_end"}
          {:event "document_end"}
          {:event "document_start" :explicit true}
          {:event "sequence_start" :flow true}
          {:event "scalar" :value "b"}
          {:event "sequence_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse "--- [a]\n--- [b]\n"))))

(deftest marks-an-explicit-end-on-an-implicit-document
  (is (= true
         (:explicit
          (first
           (filter #(= "document_end" (:event %))
                   (parse "key: value\n...\n")))))))

(deftest document-tag-directives-can-override-default-handles
  (is (= "tag:example.com,2026:value"
         (:tag
          (first
           (filter #(= "scalar" (:event %))
                   (parse
                    "%TAG ! tag:example.com,2026:\n--- !value data\n")))))))

(deftest parses-nested-block-collections
  (is (= [{:event "stream_start"}
          {:event "document_start"}
          {:event "mapping_start" :flow false}
          {:event "scalar" :value "parent"}
          {:event "sequence_start" :flow false}
          {:event "scalar" :value "item1"}
          {:event "mapping_start" :flow false}
          {:event "scalar" :value "nested"}
          {:event "mapping_start" :flow false}
          {:event "scalar" :value "key"}
          {:event "scalar" :value "value"}
          {:event "mapping_end"}
          {:event "mapping_end"}
          {:event "sequence_end"}
          {:event "mapping_end"}
          {:event "document_end"}
          {:event "stream_end"}]
         (parse
          (str "parent:\n"
               "  - item1\n"
               "  - nested:\n"
               "      key: value\n")))))

(deftest parses-empty-input
  (is (= [{:event "stream_start"}
          {:event "stream_end"}]
         (parse ""))))

(deftest preserves-unicode-scalar-content
  (let [events (parse
                (str "\uFEFFplain: café 😀\n"
                     "quoted: \"naïve 🐍\"\n"))
        values (mapv :value
                     (filter #(= "scalar" (:event %)) events))]
    (is (= ["plain" "café 😀" "quoted" "naïve 🐍"] values))))

(deftest preserves-unclosed-final-block-scalar
  (let [scalar
        (first
         (filter #(= "scalar" (:event %))
                 (parse "|\n  line1\n  line2\n  line3")))]
    (is (= "line1\nline2\nline3" (:value scalar)))))

(deftest parses-deeply-nested-flow-linearly
  (let [depth 100
        input (str (apply str (repeat depth "["))
                   "a"
                   (apply str (repeat depth "]")))
        events (parse input)]
    (is (= (+ 5 (* 2 depth)) (count events)))
    (is (= depth
           (count (filter #(= "sequence_start" (:event %)) events))))
    (is (= depth
           (count (filter #(= "sequence_end" (:event %)) events))))))
