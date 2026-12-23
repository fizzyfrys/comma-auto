package ai.comma.auto.car

import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

class CommaCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        // Only the real Android Auto may show and control the app; otherwise any app on the phone could.
        return HostValidator.Builder(applicationContext)
            .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
            .build()
    }

    override fun onCreateSession(): Session {
        return CommaCarSession()
    }
}
