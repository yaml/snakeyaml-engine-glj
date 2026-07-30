(ns snakeyaml-engine.scanner-test
  (:require [clojure.test :refer [deftest is testing]]
            [snakeyaml-engine.scanner :as scanner]
            [snakeyaml-engine.types :as types]))

(defn- token-types [yaml]
  (mapv #(aget % types/token-type)
        (scanner/tokens (scanner/scan yaml))))

(defn- scalar-values [yaml]
  (->> (scanner/tokens (scanner/scan yaml))
       (filter #(= types/scalar-token (aget % types/token-type)))
       (mapv #(aget % types/token-value))))

(deftest scans-simple-block-mapping
  (is (= [types/stream-start-token
          types/block-mapping-start-token
          types/key-token
          types/scalar-token
          types/value-token
          types/scalar-token
          types/block-end-token
          types/stream-end-token]
         (token-types "name: YAML\n")))
  (is (= ["name" "YAML"] (scalar-values "name: YAML\n"))))

(deftest scans-flow-collections
  (is (= [types/stream-start-token
          types/flow-sequence-start-token
          types/scalar-token
          types/flow-entry-token
          types/scalar-token
          types/flow-sequence-end-token
          types/stream-end-token]
         (token-types "[a, b]")))
  (is (= ["a" "b"] (scalar-values "[a, b]"))))

(deftest scans-flow-mapping
  (is (= [types/stream-start-token
          types/flow-mapping-start-token
          types/key-token
          types/scalar-token
          types/value-token
          types/scalar-token
          types/flow-entry-token
          types/key-token
          types/scalar-token
          types/value-token
          types/scalar-token
          types/flow-mapping-end-token
          types/stream-end-token]
         (token-types "{a: 1, b: 2}"))))

(deftest scans-block-sequence-and-nesting
  (is (= [types/stream-start-token
          types/block-sequence-start-token
          types/block-entry-token
          types/scalar-token
          types/block-entry-token
          types/scalar-token
          types/block-end-token
          types/stream-end-token]
         (token-types "- item1\n- item2\n")))
  (is (= [types/stream-start-token
          types/block-mapping-start-token
          types/key-token
          types/scalar-token
          types/value-token
          types/block-sequence-start-token
          types/block-entry-token
          types/scalar-token
          types/block-entry-token
          types/block-mapping-start-token
          types/key-token
          types/scalar-token
          types/value-token
          types/block-mapping-start-token
          types/key-token
          types/scalar-token
          types/value-token
          types/scalar-token
          types/block-end-token
          types/block-end-token
          types/block-end-token
          types/block-end-token
          types/stream-end-token]
         (token-types
          (str "parent:\n"
               "  - item1\n"
               "  - nested:\n"
               "      key: value\n")))))

(deftest scans-document-markers-and-directives
  (is (= [types/stream-start-token
          types/document-start-token
          types/block-mapping-start-token
          types/key-token
          types/scalar-token
          types/value-token
          types/scalar-token
          types/block-end-token
          types/document-end-token
          types/stream-end-token]
         (token-types "---\nkey: value\n...\n")))
  (let [tokens (scanner/tokens
                (scanner/scan "%YAML 1.1\n---\nkey: value\n"))
        version (second tokens)]
    (is (= types/version-directive-token
           (aget version types/token-type)))
    (is (= 1 (aget version types/token-major)))
    (is (= 1 (aget version types/token-minor))))
  (let [tokens (scanner/tokens
                (scanner/scan
                 "%TAG !yaml! tag:yaml.org,2002:\n---\n!yaml!str value\n"))
        directive (second tokens)]
    (is (= types/tag-directive-token
           (aget directive types/token-type)))
    (is (= "!yaml!" (aget directive types/token-value)))
    (is (= "tag:yaml.org,2002:"
           (aget directive types/token-prefix)))))

(deftest scans-quoted-and-block-scalars
  (testing "quoted escapes"
    (is (= ["a'b" "a\nb"]
           (scalar-values "['a''b', \"a\\nb\"]"))))
  (testing "literal block scalar"
    (is (= ["key" "line one\nline two\n"]
           (scalar-values "key: |\n  line one\n  line two\n")))))

(deftest scans-anchors-aliases-and-tags
  (let [tokens (scanner/tokens
                (scanner/scan "[&x a, *x, !!str b]"))
        semantic (filter #(contains? #{types/anchor-token
                                      types/alias-token
                                      types/tag-token}
                                    (aget % types/token-type))
                         tokens)]
    (is (= [types/anchor-token types/alias-token types/tag-token]
           (mapv #(aget % types/token-type) semantic)))
    (is (= ["x" "x" "!!"]
           (mapv #(aget % types/token-value) semantic)))
    (is (= "str" (aget (last semantic) types/token-suffix)))))

(deftest rejects-invalid-token-and-tags
  (is (thrown? #?(:clj Exception :glj go/any)
               (scanner/scan "@invalid")))
  (doseq [tag ["!foo,bar value"
               "!foo[bar value"
               "!foo]bar value"
               "!foo{bar value"
               "!foo}bar value"
               "!foo#bar value"
               "!foo\"bar value"
               "!foo<bar value"
               "!foo>bar value"
               "!foo\\bar value"]]
    (is (thrown? #?(:clj Exception :glj go/any)
                 (scanner/scan tag)))))
