package com.corp.lab.app;

import android.os.AsyncTask;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {

    private EditText usernameField;
    private EditText passwordField;
    private TextView statusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        usernameField = findViewById(R.id.username);
        passwordField = findViewById(R.id.password);
        statusView = findViewById(R.id.status);
        Button loginButton = findViewById(R.id.login_button);

        String existingToken = TokenStore.getToken(this);
        if (existingToken != null) {
            statusView.setText("Already logged in as employee " + TokenStore.getEmployeeId(this));

            checkForUpdateInBackground();
        }

        loginButton.setOnClickListener(v -> doLogin());
    }

    private void checkForUpdateInBackground() {
        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... voids) {
                UpdateChecker.checkForUpdate(MainActivity.this);
                return null;
            }
        }.execute();
    }

    private void doLogin() {
        String username = usernameField.getText().toString();
        String password = passwordField.getText().toString();
        statusView.setText("Logging in...");

        new AsyncTask<Void, Void, JSONObject>() {
            @Override
            protected JSONObject doInBackground(Void... voids) {
                return AuthClient.login(username, password);
            }

            @Override
            protected void onPostExecute(JSONObject result) {
                if (result == null) {
                    statusView.setText("Login failed");
                    return;
                }
                try {
                    String token = result.getString("token");
                    String employeeId = String.valueOf(result.getInt("employee_id"));
                    TokenStore.save(MainActivity.this, token, employeeId);
                    statusView.setText("Logged in as employee " + employeeId);

                    checkForUpdateInBackground();
                } catch (Exception e) {
                    statusView.setText("Login response error");
                }
            }
        }.execute();
    }
}