
constexpr uint8_t VOLTAGE_PIN = A0;

constexpr float R1 = 10000.0f;
constexpr float R2 = 2200.0f;
constexpr float VREF = 5.0f;

constexpr float CALIBRATION = 1.0f;
constexpr int SAMPLE_COUNT = 32;
constexpr unsigned long INTERVAL = 100;

unsigned long lastUpdate = 0;

float readBatteryVoltage() {
    uint32_t sum = 0;

    for (int i = 0; i < SAMPLE_COUNT; i++) {
        sum += analogRead(VOLTAGE_PIN);
    }

    float adc = (float)sum / SAMPLE_COUNT;
    float inputVoltage = adc * VREF / 1024.0f;
    float batteryVoltage = inputVoltage * (R1 + R2) / R2;

    return batteryVoltage * CALIBRATION;
}

void setup() {
    Serial.begin(115200);
    pinMode(VOLTAGE_PIN, INPUT);
    analogReference(DEFAULT);
}

void loop() {
    unsigned long now = millis();

    if (now - lastUpdate >= INTERVAL) {
        lastUpdate = now;

        float voltage = readBatteryVoltage();

        Serial.print("Battery_V:");
        Serial.println(voltage, 3);
    }
}
