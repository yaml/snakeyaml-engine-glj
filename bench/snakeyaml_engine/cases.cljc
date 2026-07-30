;; SPDX-License-Identifier: MIT
(ns snakeyaml-engine.cases
  (:require [clojure.string :as str]))

(defn- flow-nested [depth]
  (str (apply str (repeat depth "["))
       "a, b"
       (apply str (repeat depth "]"))
       "\n"))

(defn- block-deep [levels width]
  (str/join
   (for [k (range width)]
     (str "key" k ":\n"
          (str/join
           (for [level (range 1 (inc levels))]
             (str (apply str (repeat level "  "))
                  "n" level ":\n")))
          (let [pad (apply str (repeat (inc levels) "  "))]
            (str pad "- one\n"
                 pad "- two\n"
                 pad "- three\n"))))))

(defn- scalars-doc [lines]
  (str "literal: |\n"
       (str/join
        (for [i (range lines)]
          (str "  line " i " of the text\n")))
       "folded: >\n"
       (str/join
        (for [i (range lines)]
          (str "  word" i " and more\n")))
       "plain: this is a plain scalar\n"
       "quoted: \"a double quoted scalar\"\n"))

(def mixed-small
  (str "name: YAML\n"
       "version: 1.2\n"
       "tags: [a, b, c]\n"
       "map: {x: 1, y: 2}\n"
       "list:\n"
       "- one\n"
       "- two\n"
       "anchor: &a value\n"
       "alias: *a\n"))

(defn- json-like [entries]
  (str/join
   (for [i (range entries)]
     (str "\"key-" i "\": \"value \\\"quoted\\\" text\\tnumber "
          i " and a longer tail of words\"\n"))))

(def cases
  [["flow-nested-8" (flow-nested 8) 1]
   ["flow-nested-10" (flow-nested 10) 1]
   ["flow-nested-12" (flow-nested 12) 1]
   ["block-deep" (block-deep 8 12) 1]
   ["scalars" (scalars-doc 40) 1]
   ["mixed-small" mixed-small 50]
   ["json-like" (json-like 30) 1]])
