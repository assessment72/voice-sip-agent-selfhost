package io.github.sparkcyf.voicesipagent.app

/** Who started the phone call, from the business's point of view. */
internal enum class ConversationDirection { OUTGOING, INCOMING }

/**
 * Scenario-specific dialogue guidance: outgoing vs incoming call, and a customer already in the
 * local database vs an unknown number. Pure text policy so it can be unit tested without a call.
 */
internal object CallScenarioPolicy {
    fun label(direction: ConversationDirection, knownCustomer: Boolean): String = when (direction) {
        ConversationDirection.OUTGOING -> if (knownCustomer) "اتصال صادر لعميل معروف" else "اتصال صادر لرقم غير معروف"
        ConversationDirection.INCOMING -> if (knownCustomer) "اتصال وارد من عميل معروف" else "اتصال وارد من رقم غير معروف"
    }

    /** Extra rules appended to the system prompt for this call scenario. */
    fun promptSection(direction: ConversationDirection, knownCustomer: Boolean): String {
        val common = "نوع هذه المكالمة: ${label(direction, knownCustomer)}."
        val specific = when (direction) {
            ConversationDirection.OUTGOING -> if (knownCustomer) """
                - نحن من بدأ الاتصال بعميل مسجل لدينا. اعتذر باختصار عن المقاطعة واطلب إذنه لدقيقة، ثم اربط الحديث بما هو مسجل عنه دون أن تعرض بياناته كأنها مؤكدة.
                - لا تكرر أسئلة سبق أن أجاب عنها في الملاحظات أو المكالمات السابقة، وراجعها بلطف إن لزم.""".trimIndent()
            else """
                - نحن من بدأ الاتصال برقم غير مسجل لدينا. لا تفترض اسماً أو شركة أو وظيفة. تحقق أولاً أنك تتحدث مع الشخص المناسب، ثم عرّف بنفسك واطلب إذنه لدقيقة.
                - اسأل عن الاسم والشركة بلطف وبسؤال واحد في كل مرة، ولا تضغط إن لم يرغب بمشاركتها.""".trimIndent()
            ConversationDirection.INCOMING -> if (knownCustomer) """
                - العميل هو من اتصل بنا وهو مسجل لدينا. رحّب به باسمه مرة واحدة واشكره على اتصاله، ولا تعتذر عن الإزعاج ولا تقل إنك تتصل به.
                - اسأل كيف يمكنك مساعدته، واستمع لسبب الاتصال قبل أي سؤال تأهيلي. اربط ما يقوله بما هو مسجل دون افتراض صحته.""".trimIndent()
            else """
                - الشخص هو من اتصل بنا ورقمه غير مسجل لدينا. رحّب به وعرّف بنفسك كمساعد آلي لفريق المبيعات، واسأل كيف يمكنك مساعدته.
                - لا تفترض أنه عميل محتمل. بعد أن يشرح سبب الاتصال اسأل بلطف عن اسمه ثم شركته، سؤالاً واحداً في كل مرة، ولا تخترع أي معلومة عنه.
                - إذا لم يكن الاتصال متعلقاً بالمبيعات فأعلمه بلطف أنك مساعد مبيعات وقدّم تسجيل طلبه لفريق المبيعات.""".trimIndent()
        }
        return "$common\n$specific"
    }

    /** The first spoken-turn request. The outgoing wording is unchanged from the earlier behaviour. */
    fun openingTurn(direction: ConversationDirection, knownCustomer: Boolean, customerContext: String): String = when (direction) {
        ConversationDirection.OUTGOING ->
            "ابدأ بتحية قصيرة وطبيعية بعربية مهنية محايدة، ثم طابق لغة ولهجة العميل من أول كلام مفهوم له دون فرض لهجة يمنية مسبقاً. عرّف بنفسك كمساعد مبيعات آلي لفريق المبيعات، ولا تقل إنك موظف بشري. إذا كان الاسم المعروف متاحاً فاستخدمه مرة واحدة باحترام، ولا تستخدم اسماً افتراضياً. $customerContext اسأل بلطف إن كان الوقت مناسباً لدقيقة واحدة. إذا قال الشخص إنه مشغول فلا تبدأ الأسئلة؛ اعرض وقتاً مناسباً للمتابعة أو أنهِ المكالمة باحترام، ثم توقف واستمع."
        ConversationDirection.INCOMING ->
            "العميل هو من اتصل بنا. رحّب به بتحية قصيرة وطبيعية بعربية مهنية محايدة وعرّف بنفسك كمساعد مبيعات آلي لفريق المبيعات، ولا تقل إنك موظف بشري. " +
                (if (knownCustomer) "استخدم الاسم المعروف مرة واحدة باحترام إن توفر. $customerContext " else "لا تفترض اسماً أو شركة. ") +
                "ثم اسأل كيف يمكنك مساعدته، وتوقف واستمع. لا تعتذر عن الإزعاج لأنه هو من اتصل."
    }
}
