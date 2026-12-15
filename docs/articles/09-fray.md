# Fray: スレッドの切り替わりを制御して、並行バグを再現可能な形で見つける

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 9 本目です。Fray を使った実験は、`main` にはマージしていない実験用ブランチ `exp/no-tla-interleaving` にあります。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) にあります。

## どういうものか

並行処理のテストは、普通にスレッドを動かして何度も繰り返す方法だと、たまたま起きる割り込み方にしか当たりません。バグを見つけた回があっても、同じ割り込み方を再現するのも困難です。

[Fray](https://github.com/cmu-pasta/fray) は、カーネギーメロン大学の研究グループが作った、JVM の並行処理のテストツールです。テスト対象のスレッドの実行を Fray が握り、**どのスレッドをいつ切り替えるかを自分で決めながら**、いろいろな割り込み方を順に試します。

- **スケジューラ**: 割り込み方の選び方（PCT や POS など）を選べます。
- **再現**: 失敗した回の割り込み方を記録しておき、同じ順で再実行できます。
- **JUnit に載る**: `@FrayTest` を付けたテストメソッドとして書けます。Gradle のプラグインを入れると `frayTest` タスクが使えます。

TLA+（[解説記事 1](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/01-tla-plus.md)）が「モデルの全状態」を調べるのに対し、Fray は「**実際の Java コード**を、書いたテストの範囲で、いろいろな割り込み方で」調べます。

## Hello World: 更新が消えるバグ

TLA+ の Hello World と同じ題材です。2 つのスレッドが、カウンタを「読んでから、1 足して書く」処理を 1 回ずつ行います。

```kotlin
plugins {
    java
    id("org.pastalab.fray.gradle") version "0.9.3"
}
```

```java
@ExtendWith(FrayTestExtension.class)
class LostUpdateFrayTest {

    static class Counter {
        final AtomicInteger value = new AtomicInteger();

        void increment() {
            int tmp = value.get(); // Read
            value.set(tmp + 1);    // Write
        }
    }

    @FrayTest(iterations = 100)
    void twoIncrementsAreBothCounted() throws InterruptedException {
        Counter counter = new Counter();
        Thread a = new Thread(counter::increment);
        Thread b = new Thread(counter::increment);
        a.start();
        b.start();
        a.join();
        b.join();
        assertEquals(2, counter.value.get());
    }
}
```

実行します。

```bash
./gradlew frayTest
```

Fray は 2 回目の試行で失敗する割り込み方を見つけました。

```text
LostUpdateFrayTest > twoIncrementsAreBothCounted() > [1] FAILED
    org.opentest4j.AssertionFailedError: expected: <2> but was: <1>
```

実行の記録は `build/fray/fray-report/` に残ります。

### 動かしてみて分かった注意点

最初は `AtomicInteger` ではなく、普通の `int value;` のフィールドで書きました。このときは **100 回すべて通り、バグを見つけられませんでした**（実測）。`AtomicInteger` に変えると、2 回目で見つかりました。

Fray がスレッドを切り替えられるのは、ロック、`Atomic`、`volatile`、スレッドの開始と終了といった、**同期に関わる操作の地点**が中心だと考えられます（私の推定です）。普通のフィールドの読み書きの間は、切り替え地点に入っていないようです。逆に言えば、テスト対象の共有状態が「同期操作を経由して」読み書きされていることが、見つけられる前提になります。

そのほか、はじめて実行するとき、ビルドの中で JDK（Amazon Corretto 25）のアーカイブをダウンロードします。ダウンロード込みで、上の Hello World のビルドは 49 秒でした。

## このリポジトリでの活用例

### 試した問題: 追い越し上限 `K` が破れるバグ

本編の 4 章に書いた実バグです。CAS 競合のあと、Java は「コミット枠を返す」と「キューの先頭に戻る」を別々のロックで行っていました。その隙間に待機中の `PREMIUM` が入ると、追い越し回数に数えられないまま `STANDARD` を追い越せて、上限 `K` が破れます。

「TLA+ を使わず、Java のアサートだけで同じバグを見つけられるか」を、実験用ブランチ `exp/no-tla-interleaving` で試しました。

- テスト: [AdmissionInterleavingFrayTest.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/no-tla-interleaving/backend-guarded/src/test/java/com/example/overbooking/guarded/AdmissionInterleavingFrayTest.java)。`STANDARD` 2 人と `PREMIUM` 2 人が、待機キュー（[PriorityAdmissionQueue.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/service/PriorityAdmissionQueue.java)）に並びます。「`STANDARD` が待っている間に、後から来た `PREMIUM` が入れるのは `K` 件まで」をアサートします。
- 設定: [build.gradle.kts](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/no-tla-interleaving/backend-guarded/build.gradle.kts) にプラグインを 1 行足しただけです。実行は `./gradlew :backend-guarded:frayTest` です。

修正前の挙動に一時的に戻して比べた結果です（ブランチ内の README「実験 6」）。

| 方法 | 修正前のコード | 修正後のコード |
| --- | --- | --- |
| Fray（POS スケジューラ） | 4 回とも 1〜5 回目で失敗、0.5 秒以内 | 2,000 回すべて成功（1,866 通りの実行順） |
| 普通のスレッドで 2,000 回繰り返す | 6 回中 4 回だけ失敗（442〜1,498 回目） | 未計測 |

この規模のキューなら、TLA+ を書かなくても、Java のアサートと Fray でこのバグは見つかりました。

ただし、公平な比較ではありません。テストを書いたのはバグを知ったあとで、「どのクライアントを何人置くか」「何をアサートするか」に、その知識が入っています。

## 今後の課題

- **書いたワークロードの範囲しか調べない**: TLC は小さなモデルの全状態を調べますが、Fray は書いたテスト（クライアントの数、呼び出しの順）の範囲だけです。バグの形を知らないと、見つかるワークロードを書けません。
- **「いつか必ず終わる」は調べられない**: `Termination` のような時間をまたぐ性質は、アサートでは書けません。
- **約束を何と書くかは別に考える必要がある**: 今回のアサートは、TLA+ の `BoundedOvertakes` を考えたあとだったから書けました。「何を約束すべきか」を整理する段階で、TLA+ が効いたというのが今の見立てです。
- **まだ新しいツール**: バージョンは 0.x で、ビルドの途中で JDK をダウンロードします。そのため `main` には入れていません。
- **コストの見直し**: CI に常時入れるなら、反復回数とビルド時間を決める必要があります。

## 参考

- [Fray（GitHub）](https://github.com/cmu-pasta/fray)
