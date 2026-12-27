use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpListener;
use tokio::time::timeout;

pub const AUTH: floofgens_api::Auth<'static> = floofgens_api::Auth {
    username: "reader",
    api_key: "example-key",
};
pub const DEADLINE: Duration = Duration::from_secs(5);

pub struct Stub(TcpListener);

impl Stub {
    pub async fn bind() -> Self {
        Self(TcpListener::bind("127.0.0.1:0").await.unwrap())
    }

    pub fn origin(&self) -> String {
        format!("http://{}", self.0.local_addr().unwrap())
    }

    pub fn listener(&self) -> &TcpListener {
        &self.0
    }

    pub async fn respond(
        &self,
        status: u16,
        headers: &[(&str, &str)],
        body: &str,
    ) -> RecordedRequest {
        RecordedRequest(
            timeout(DEADLINE, async {
                let (socket, _) = self.0.accept().await.unwrap();
                let mut socket = BufReader::new(socket);
                let mut request = String::new();
                let mut length = 0;
                loop {
                    let offset = request.len();
                    assert_ne!(socket.read_line(&mut request).await.unwrap(), 0);
                    let line = &request[offset..];
                    if line == "\r\n" {
                        break;
                    }
                    if let Some((name, value)) = line.split_once(':') {
                        if name.eq_ignore_ascii_case("content-length") {
                            length = value.trim().parse().unwrap();
                        }
                    }
                }
                let mut payload = vec![0; length];
                socket.read_exact(&mut payload).await.unwrap();
                request.push_str(std::str::from_utf8(&payload).unwrap());

                let mut response = format!(
                    "HTTP/1.1 {status} Stub\r\nContent-Length: {}\r\nConnection: close\r\n",
                    body.len()
                );
                for (name, value) in headers {
                    response.push_str(&format!("{name}: {value}\r\n"));
                }
                response.push_str("\r\n");
                response.push_str(body);
                socket
                    .get_mut()
                    .write_all(response.as_bytes())
                    .await
                    .unwrap();
                request
            })
            .await
            .expect("expected HTTP request"),
        )
    }
}

#[derive(Debug)]
pub struct RecordedRequest(pub String);

impl std::ops::Deref for RecordedRequest {
    type Target = str;

    fn deref(&self) -> &str {
        &self.0
    }
}

impl std::fmt::Display for RecordedRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

impl RecordedRequest {
    pub fn request_line(&self) -> &str {
        self.0.lines().next().unwrap()
    }

    pub fn target(&self) -> &str {
        self.request_line().split(' ').nth(1).unwrap()
    }

    pub fn path(&self) -> &str {
        self.target().split('?').next().unwrap()
    }

    pub fn query(&self) -> Option<&str> {
        self.target().split_once('?').map(|(_, query)| query)
    }

    fn headers(&self) -> impl Iterator<Item = (&str, &str)> {
        self.0
            .lines()
            .skip(1)
            .take_while(|line| !line.is_empty())
            .filter_map(|line| line.split_once(':'))
    }

    pub fn has_header_name(&self, name: &str) -> bool {
        self.headers()
            .any(|(key, _)| key.eq_ignore_ascii_case(name))
    }

    pub fn has_header(&self, expected: &str) -> bool {
        let (name, value) = expected.split_once(':').unwrap();
        self.headers()
            .any(|(key, actual)| key.eq_ignore_ascii_case(name) && actual.trim() == value.trim())
    }

    pub fn body(&self) -> &str {
        self.0
            .split_once("\r\n\r\n")
            .map(|(_, body)| body)
            .unwrap_or("")
    }
}
