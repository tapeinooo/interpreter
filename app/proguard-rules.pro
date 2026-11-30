# 縮小（R8）の設定。app.interpreter をアプリのパッケージ名に置き換える。
# 設定に名前で保存している列挙型の名前は残す
-keepclassmembers enum app.interpreter.** { *; }
# スタックトレースを読みやすく
-keepattributes SourceFile,LineNumberTable
